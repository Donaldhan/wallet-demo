-- =============================================================================
-- V06 提币账务：冻结 / 结算 / 失败释放 / 超额冻结防护
-- 验证点：
--   1. 提交提币：可用 -101，冻结 +101（同一账本事务，借贷平衡）。
--   2. 提币成功：冻结 -101，清算 +101；链上支出 100 + 手续费收入 1。
--   3. 提币失败：冻结释放回可用，余额回到冻结前。
--   4. 超额冻结被条件更新拦截（影响行数 = 0）。
--   5. 科目余额始终等于分录净额，且所有账本事务借贷平衡。
-- =============================================================================
SET NAMES utf8mb4;
USE cex_custody;

START TRANSACTION;

SELECT available_amount INTO @before
FROM v_account_balance WHERE account_no = '1001:ETH:USDT:AVA';
CALL p_assert_eq(@before, 1000000000, 'V06 初始可用余额异常');

-- -----------------------------------------------------------------------------
-- 1. 提交提币：冻结 101 USDT（100 到账 + 1 手续费）
-- -----------------------------------------------------------------------------
CALL p_post_ledger_tx('LT-V06-FRZ', 'WITHDRAWAL_FREEZE', 'WD-V06-001', 'ETH', 'USDT', 2, 101000000);
CALL p_post_entry('LT-V06-FRZ', '1001:ETH:USDT:AVA', 'DEBIT', 101000000, '提币冻结-可用转冻结');
CALL p_post_entry('LT-V06-FRZ', '1001:ETH:USDT:FRZ', 'CREDIT', 101000000, '提币冻结-冻结增加');

CALL p_move_balance('1001:ETH:USDT:AVA', -101000000, 0, @rc);
CALL p_assert(@rc = 1, 'V06 冻结扣减可用余额失败');
CALL p_move_balance('1001:ETH:USDT:FRZ', 101000000, 101000000, @rc);
CALL p_assert(@rc = 1, 'V06 冻结金额入账失败');

SELECT total_amount, frozen_amount, available_amount INTO @total, @frozen, @avail
FROM v_account_balance WHERE account_no = '1001:ETH:USDT:AVA';
CALL p_assert_eq(@total, 899000000, 'V06 冻结后总余额错误');
CALL p_assert_eq(@avail, 899000000, 'V06 冻结后可用余额错误');
SELECT frozen_amount INTO @frozen2 FROM v_account_balance WHERE account_no = '1001:ETH:USDT:FRZ';
CALL p_assert_eq(@frozen2, 101000000, 'V06 冻结科目金额错误');

-- -----------------------------------------------------------------------------
-- 2. 提币成功结算：冻结 -101，清算 +101
-- -----------------------------------------------------------------------------
CALL p_post_ledger_tx('LT-V06-SET', 'WITHDRAWAL_SETTLE', 'WD-V06-001', 'ETH', 'USDT', 2, 101000000);
CALL p_post_entry('LT-V06-SET', '1001:ETH:USDT:FRZ', 'DEBIT', 101000000, '结算扣减冻结');
CALL p_post_entry('LT-V06-SET', 'P:CLEARING:ETH:USDT', 'CREDIT', 101000000, '提币清算入账');

CALL p_move_balance('1001:ETH:USDT:FRZ', -101000000, -101000000, @rc);
CALL p_assert(@rc = 1, 'V06 结算扣减冻结失败');
CALL p_move_balance('P:CLEARING:ETH:USDT', 101000000, 0, @rc);
CALL p_assert(@rc = 1, 'V06 提币清算入账失败');

-- 链上实际支出 100：借记清算，贷记平台钱包资产
CALL p_post_ledger_tx('LT-V06-PAY', 'WITHDRAWAL_SETTLE', 'WD-V06-001-PAYOUT', 'ETH', 'USDT', 2, 100000000);
CALL p_post_entry('LT-V06-PAY', 'P:CLEARING:ETH:USDT', 'DEBIT', 100000000, '链上支付冲减清算');
CALL p_post_entry('LT-V06-PAY', 'P:WALLET:ETH:USDT', 'CREDIT', 100000000, '链上支付减少平台资产');
CALL p_move_balance('P:CLEARING:ETH:USDT', -100000000, 0, @rc);
CALL p_assert(@rc = 1, 'V06 清算冲减失败');
CALL p_move_balance('P:WALLET:ETH:USDT', -100000000, 0, @rc);
CALL p_assert(@rc = 1, 'V06 平台资产扣减失败');

-- 手续费收入 1：借记清算，贷记手续费收入
CALL p_post_ledger_tx('LT-V06-FEE', 'FEE', 'WD-V06-001-FEE', 'ETH', 'USDT', 2, 1000000);
CALL p_post_entry('LT-V06-FEE', 'P:CLEARING:ETH:USDT', 'DEBIT', 1000000, '手续费结转');
CALL p_post_entry('LT-V06-FEE', 'P:FEE:USDT', 'CREDIT', 1000000, '手续费收入');
CALL p_move_balance('P:CLEARING:ETH:USDT', -1000000, 0, @rc);
CALL p_assert(@rc = 1, 'V06 手续费结转失败');
CALL p_move_balance('P:FEE:USDT', 1000000, 0, @rc);
CALL p_assert(@rc = 1, 'V06 手续费收入入账失败');

SELECT total_amount INTO @clearing FROM v_account_balance WHERE account_no = 'P:CLEARING:ETH:USDT';
CALL p_assert_eq(@clearing, 0, 'V06 提币清算科目未结清');
SELECT total_amount INTO @fee_income FROM v_account_balance WHERE account_no = 'P:FEE:USDT';
CALL p_assert_eq(@fee_income, 1000000, 'V06 手续费收入金额错误');
SELECT total_amount INTO @platform_asset FROM v_account_balance WHERE account_no = 'P:WALLET:ETH:USDT';
CALL p_assert_eq(@platform_asset, 1400000000, 'V06 平台资产扣减金额错误');

-- -----------------------------------------------------------------------------
-- 3. 提币失败：冻结释放回可用
-- -----------------------------------------------------------------------------
CALL p_post_ledger_tx('LT-V06-FRZ2', 'WITHDRAWAL_FREEZE', 'WD-V06-002', 'ETH', 'USDT', 2, 50000000);
CALL p_post_entry('LT-V06-FRZ2', '1001:ETH:USDT:AVA', 'DEBIT', 50000000, '提币冻结');
CALL p_post_entry('LT-V06-FRZ2', '1001:ETH:USDT:FRZ', 'CREDIT', 50000000, '提币冻结');
CALL p_move_balance('1001:ETH:USDT:AVA', -50000000, 0, @rc);
CALL p_assert(@rc = 1, 'V06 二次冻结失败');
CALL p_move_balance('1001:ETH:USDT:FRZ', 50000000, 50000000, @rc);
CALL p_assert(@rc = 1, 'V06 二次冻结入账失败');

SELECT available_amount INTO @mid FROM v_account_balance WHERE account_no = '1001:ETH:USDT:AVA';
CALL p_assert_eq(@mid, 849000000, 'V06 二次冻结后可用余额错误');

CALL p_post_ledger_tx('LT-V06-REL', 'WITHDRAWAL_RELEASE', 'WD-V06-002', 'ETH', 'USDT', 2, 50000000);
CALL p_post_entry('LT-V06-REL', '1001:ETH:USDT:FRZ', 'DEBIT', 50000000, '失败释放冻结');
CALL p_post_entry('LT-V06-REL', '1001:ETH:USDT:AVA', 'CREDIT', 50000000, '失败释放回可用');
CALL p_move_balance('1001:ETH:USDT:FRZ', -50000000, -50000000, @rc);
CALL p_assert(@rc = 1, 'V06 释放冻结失败');
CALL p_move_balance('1001:ETH:USDT:AVA', 50000000, 0, @rc);
CALL p_assert(@rc = 1, 'V06 释放回可用失败');

SELECT available_amount INTO @after_release
FROM v_account_balance WHERE account_no = '1001:ETH:USDT:AVA';
CALL p_assert_eq(@after_release, 899000000, 'V06 释放后可用余额未恢复');

-- -----------------------------------------------------------------------------
-- 4. 超额冻结防护：条件更新必须 0 行
-- -----------------------------------------------------------------------------
UPDATE account_balance b
JOIN ledger_account a ON a.id = b.account_id
SET b.frozen_amount = b.frozen_amount + 999999999999, b.version = b.version + 1
WHERE a.account_no = '1001:ETH:USDT:AVA'
  AND b.frozen_amount + 999999999999 <= b.total_amount;
SET @rc = ROW_COUNT();
CALL p_assert(@rc = 0, 'V06 超额冻结未被拦截');

-- -----------------------------------------------------------------------------
-- 5. 全局不变式
-- -----------------------------------------------------------------------------
SELECT COUNT(*) INTO @unbalanced
FROM ledger_transaction lt
JOIN (SELECT ledger_transaction_id,
             SUM(CASE WHEN direction = 'DEBIT'  THEN amount ELSE 0 END) AS d,
             SUM(CASE WHEN direction = 'CREDIT' THEN amount ELSE 0 END) AS c
      FROM ledger_entry GROUP BY ledger_transaction_id) x
  ON x.ledger_transaction_id = lt.id
WHERE x.d <> x.c;
CALL p_assert(@unbalanced = 0, 'V06 存在借贷不平衡的账本事务');

-- 科目余额 = 分录净额（资产类科目取借方净额，负债/权益类取贷方净额）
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
CALL p_assert(@mismatch = 0, 'V06 科目余额与分录净额不一致');

ROLLBACK;

SELECT 'V06 PASS 提币冻结/结算/释放账务' AS result;