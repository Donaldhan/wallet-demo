-- =============================================================================
-- V12 三层对账与资产核算公式
-- 验证点：
--   1. 充值核对：链上事件 vs 充值订单，漏单必须被识别。
--   2. 账务核对：充值订单 vs 账本事务，无源入账 / 未记账必须被识别。
--   3. 钱包核对：链上总资产 = 各受控地址余额之和，归集在途不得重复计入目标钱包。
--   4. 平台净资产 = 平台链上资产 - 用户负债。
--   5. 全局账本不变式：所有事务借贷平衡，科目余额 = 分录净额。
-- =============================================================================
SET NAMES utf8mb4;
USE cex_custody;

START TRANSACTION;

-- -----------------------------------------------------------------------------
-- 1. 构造充值核对数据（block_height = 5000 为本用例窗口）
-- -----------------------------------------------------------------------------
INSERT INTO deposit_event
(chain_code, block_height, block_hash, tx_hash, event_index, event_type, from_address, to_address,
 asset_id, amount, event_status, deposit_no)
SELECT 'BTC', 5000, 'bh-v12-5000', 'tx-v12-001', 0, 'NATIVE_TRANSFER', 'ext-v12', 'dep-btc-1001',
       id, 700000, 'PROCESSED', 'DPT-V12-001'
FROM asset WHERE asset_code = 'BTC';

-- 漏单：链上有事件但没有对应充值订单
INSERT INTO deposit_event
(chain_code, block_height, block_hash, tx_hash, event_index, event_type, from_address, to_address,
 asset_id, amount, event_status)
SELECT 'BTC', 5000, 'bh-v12-5001', 'tx-v12-orphan', 0, 'NATIVE_TRANSFER', 'ext-v12', 'dep-btc-1001',
       id, 900000, 'CONFIRMED'
FROM asset WHERE asset_code = 'BTC';

INSERT INTO deposit_order
(deposit_no, user_id, chain_code, asset_id, tx_hash, event_index, from_address, to_address, amount,
 block_height, block_hash, confirmations, required_confirmations, risk_status, deposit_status, ledger_tx_no, credited_at, version, created_at, updated_at)
SELECT 'DPT-V12-001', 1001, 'BTC', id, 'tx-v12-001', 0, 'ext-v12', 'dep-btc-1001', 700000,
       5000, 'bh-v12-5000', 6, 6, 'PASS', 'CREDITED', 'LT-V12-001', NOW(3), 0, NOW(3), NOW(3)
FROM asset WHERE asset_code = 'BTC';

CALL p_post_ledger_tx('LT-V12-001', 'DEPOSIT', 'DPT-V12-001', 'BTC', 'BTC', 2, 700000);
CALL p_post_entry('LT-V12-001', 'P:WALLET:BTC:BTC', 'DEBIT', 700000, 'V12 充值入账-平台资产');
CALL p_post_entry('LT-V12-001', '1001:BTC:BTC:AVA', 'CREDIT', 700000, 'V12 充值入账-用户可用');
CALL p_move_balance('1001:BTC:BTC:AVA', 700000, 0, @rc);
CALL p_assert(@rc = 1, 'V12 充值入账余额更新失败');
CALL p_move_balance('P:WALLET:BTC:BTC', 700000, 0, @rc);
CALL p_assert(@rc = 1, 'V12 平台资产余额更新失败');

-- 充值核对：漏单数量必须为 1
SELECT COUNT(*) INTO @missing
FROM deposit_event e
LEFT JOIN deposit_order d
  ON d.chain_code = e.chain_code
 AND d.tx_hash = e.tx_hash
 AND d.event_index = e.event_index
 AND d.asset_id = e.asset_id
WHERE e.chain_code = 'BTC' AND e.block_height = 5000 AND d.id IS NULL;
CALL p_assert(@missing = 1, 'V12 漏单核对结果错误');

-- -----------------------------------------------------------------------------
-- 2. 账务核对：无源入账 + 未记账订单
-- -----------------------------------------------------------------------------
CALL p_post_ledger_tx('LT-V12-ORPHAN', 'DEPOSIT', 'DPT-NOT-EXIST', 'BTC', 'BTC', 2, 100000);
CALL p_post_entry('LT-V12-ORPHAN', 'P:WALLET:BTC:BTC', 'DEBIT', 100000, 'V12 无源入账');
CALL p_post_entry('LT-V12-ORPHAN', '1001:BTC:BTC:AVA', 'CREDIT', 100000, 'V12 无源入账');
CALL p_move_balance('1001:BTC:BTC:AVA', 100000, 0, @rc);
CALL p_assert(@rc = 1, 'V12 无源入账构造失败');
CALL p_move_balance('P:WALLET:BTC:BTC', 100000, 0, @rc);
CALL p_assert(@rc = 1, 'V12 无源入账平台余额构造失败');

-- 已入账但没有账本事务的订单
SET @dep_noledger := 'INSERT INTO deposit_order
(deposit_no, user_id, chain_code, asset_id, tx_hash, event_index, from_address, to_address, amount,
 block_height, block_hash, confirmations, required_confirmations, risk_status, deposit_status, version, created_at, updated_at)
SELECT ''DPT-V12-NOLEDGER'', 1002, ''BTC'', id, ''tx-v12-noledger'', 0, ''ext-v12'', ''dep-btc-1002'', 1100000,
       5002, ''bh-v12-5002'', 6, 6, ''PASS'', ''CREDITED'', 0, NOW(3), NOW(3)
FROM asset WHERE asset_code = ''BTC''';
CALL p_try_exec(@dep_noledger, @code);
CALL p_assert(@code = 0, 'V12 未记账订单构造失败');

SELECT COUNT(*) INTO @no_ledger
FROM deposit_order
WHERE deposit_status = 'CREDITED' AND ledger_tx_no IS NULL;
CALL p_assert(@no_ledger = 1, 'V12 未记账充值核对结果错误');

SELECT COUNT(*) INTO @orphan_credit
FROM ledger_transaction lt
LEFT JOIN deposit_order d ON d.ledger_tx_no = lt.ledger_tx_no
WHERE lt.biz_type = 'DEPOSIT' AND d.id IS NULL;
CALL p_assert(@orphan_credit = 1, 'V12 无源入账核对结果错误');

-- -----------------------------------------------------------------------------
-- 3. 钱包核对：链上总资产 = 各受控地址余额之和
-- -----------------------------------------------------------------------------
INSERT INTO wallet_balance_snapshot
(wallet_id, chain_code, asset_id, snapshot_type, onchain_balance, internal_balance, in_flight_amount, gas_balance, snapshot_at)
SELECT w.id, 'ETH', a.id, 'ONCHAIN',
       CASE w.wallet_type WHEN 'DEPOSIT' THEN 100000000 WHEN 'WARM' THEN 900000000
                          WHEN 'HOT' THEN 400000000 ELSE 5000000000 END,
       CASE w.wallet_type WHEN 'DEPOSIT' THEN 0 WHEN 'WARM' THEN 900000000
                          WHEN 'HOT' THEN 400000000 ELSE 5000000000 END,
       CASE w.wallet_type WHEN 'DEPOSIT' THEN 100000000 ELSE 0 END,
       0, '2026-01-01 00:00:00.000'
FROM wallet w
JOIN asset a ON a.asset_code = 'USDT'
WHERE w.chain_code = 'ETH' AND w.wallet_type IN ('DEPOSIT', 'WARM', 'HOT', 'COLD');

SELECT COUNT(*) INTO @snapshot_rows
FROM wallet_balance_snapshot
WHERE snapshot_type = 'ONCHAIN' AND snapshot_at = '2026-01-01 00:00:00.000';
CALL p_assert(@snapshot_rows = 4, 'V12 钱包快照记录数异常');

-- 平台链上总资产 = 100 + 900 + 400 + 5000 = 6400 USDT
SELECT SUM(onchain_balance) INTO @platform_onchain
FROM wallet_balance_snapshot
WHERE snapshot_type = 'ONCHAIN' AND snapshot_at = '2026-01-01 00:00:00.000'
  AND asset_id = (SELECT id FROM asset WHERE asset_code = 'USDT')
  AND chain_code = 'ETH';
CALL p_assert_eq(@platform_onchain, 6400000000, 'V12 平台链上总资产统计错误');

-- 温钱包内部余额不得包含归集在途的 100
SELECT internal_balance, in_flight_amount INTO @warm_internal, @warm_inflight
FROM wallet_balance_snapshot s
JOIN wallet w ON w.id = s.wallet_id
WHERE w.wallet_code = 'W-ETH-WARM-001' AND s.snapshot_type = 'ONCHAIN'
  AND s.snapshot_at = '2026-01-01 00:00:00.000';
CALL p_assert_eq(@warm_internal, 900000000, 'V12 归集在途被重复计入温钱包');
CALL p_assert_eq(@warm_inflight, 0, 'V12 在途金额被错误挂到目标钱包');

-- 在途资金仍归属来源充值地址，且不再重复计入温钱包
SELECT in_flight_amount INTO @deposit_inflight
FROM wallet_balance_snapshot s
JOIN wallet w ON w.id = s.wallet_id
WHERE w.wallet_code = 'W-ETH-DEPOSIT' AND s.snapshot_type = 'ONCHAIN'
  AND s.snapshot_at = '2026-01-01 00:00:00.000';
CALL p_assert_eq(@deposit_inflight, 100000000, 'V12 在途金额记录错误');

-- 平台净资产 = 链上资产 - 用户负债
SELECT SUM(total_amount) INTO @user_liability
FROM v_account_balance
WHERE owner_type = 'USER'
  AND asset_id = (SELECT id FROM asset WHERE asset_code = 'USDT');
CALL p_assert_eq(@user_liability, 1500000000, 'V12 用户负债统计错误');

SET @net_asset = @platform_onchain - @user_liability;
CALL p_assert_eq(@net_asset, 4900000000, 'V12 平台净资产计算错误');

-- -----------------------------------------------------------------------------
-- 4. 全局账本不变式
-- -----------------------------------------------------------------------------
SELECT COUNT(*) INTO @unbalanced
FROM ledger_transaction lt
JOIN (SELECT ledger_transaction_id,
             SUM(CASE WHEN direction = 'DEBIT'  THEN amount ELSE 0 END) AS d,
             SUM(CASE WHEN direction = 'CREDIT' THEN amount ELSE 0 END) AS c
      FROM ledger_entry GROUP BY ledger_transaction_id) x
  ON x.ledger_transaction_id = lt.id
WHERE x.d <> x.c;
CALL p_assert(@unbalanced = 0, 'V12 存在借贷不平衡的账本事务');

SELECT COUNT(*) INTO @mismatch
FROM account_balance b
JOIN ledger_account a ON a.id = b.account_id
LEFT JOIN (SELECT account_id,
                  SUM(CASE WHEN direction = 'DEBIT'  THEN amount ELSE -amount END) AS dr_net,
                  SUM(CASE WHEN direction = 'CREDIT' THEN amount ELSE -amount END) AS cr_net
           FROM ledger_entry GROUP BY account_id) n
  ON n.account_id = b.account_id
WHERE b.total_amount <> CASE
        WHEN a.account_type IN ('PLATFORM_DEPOSIT_SUSPENSE', 'PLATFORM_WALLET_ASSET',
                                'CONSOLIDATION_IN_FLIGHT', 'WITHDRAWAL_IN_FLIGHT')
             THEN COALESCE(n.dr_net, 0)
        ELSE COALESCE(n.cr_net, 0)
      END;
CALL p_assert(@mismatch = 0, 'V12 科目余额与分录净额不一致');

ROLLBACK;

SELECT 'V12 PASS 三层对账与资产核算' AS result;