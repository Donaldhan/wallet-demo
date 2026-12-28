-- =============================================================================
-- V04 确认数门控（未达确认数不得入账）
-- 验证点：
--   1. CONFIRMING 且确认数不足时，无法变更为 CONFIRMED。
--   2. 未 CONFIRMED 的充值无法直接 CREDITED（条件更新影响行数为 0）。
--   3. 确认数达标后，状态按 CONFIRMING -> CONFIRMED -> CREDITED 推进。
-- =============================================================================
SET NAMES utf8mb4;
USE cex_custody;

START TRANSACTION;

SET @dep_sql := 'INSERT INTO deposit_order
(deposit_no, user_id, chain_code, asset_id, tx_hash, event_index, from_address, to_address, amount,
 block_height, block_hash, confirmations, required_confirmations, risk_status, deposit_status, version, created_at, updated_at)
SELECT ''DPT-V04-001'', 1002, ''BTC'', id, ''tx-v04-001'', 0, ''ext-v04-addr'', ''dep-btc-1002'', 500000,
       1000, ''bh-v04-1000'', 3, 6, ''PASS'', ''CONFIRMING'', 0, NOW(3), NOW(3)
FROM asset WHERE asset_code = ''BTC''';
CALL p_try_exec(@dep_sql, @code);
CALL p_assert(@code = 0, 'V04 充值订单写入失败');

-- 1) 确认数不足，不得确认
UPDATE deposit_order
SET deposit_status = 'CONFIRMED', version = version + 1
WHERE deposit_no = 'DPT-V04-001' AND deposit_status = 'CONFIRMING' AND confirmations >= required_confirmations;
SET @rc = ROW_COUNT();
CALL p_assert(@rc = 0, 'V04 确认数不足仍被确认');

-- 2) 未确认状态不得入账
UPDATE deposit_order
SET deposit_status = 'CREDITED', credited_at = NOW(3), version = version + 1
WHERE deposit_no = 'DPT-V04-001' AND deposit_status = 'CONFIRMED';
SET @rc = ROW_COUNT();
CALL p_assert(@rc = 0, 'V04 未确认充值被直接入账');

SELECT deposit_status, confirmations INTO @status, @conf
FROM deposit_order WHERE deposit_no = 'DPT-V04-001';
CALL p_assert(@status = 'CONFIRMING', 'V04 状态被错误变更');
CALL p_assert_eq(@conf, 3, 'V04 确认数被错误变更');

-- 3) 新区块到达，确认数达标后可推进
UPDATE deposit_order SET confirmations = 6, version = version + 1
WHERE deposit_no = 'DPT-V04-001' AND deposit_status = 'CONFIRMING';

UPDATE deposit_order
SET deposit_status = 'CONFIRMED', version = version + 1
WHERE deposit_no = 'DPT-V04-001' AND deposit_status = 'CONFIRMING' AND confirmations >= required_confirmations;
SET @rc = ROW_COUNT();
CALL p_assert(@rc = 1, 'V04 确认数达标后仍无法确认');

UPDATE deposit_order
SET deposit_status = 'CREDITED', credited_at = NOW(3), ledger_tx_no = 'LT-V04-001', version = version + 1
WHERE deposit_no = 'DPT-V04-001' AND deposit_status = 'CONFIRMED';
SET @rc = ROW_COUNT();
CALL p_assert(@rc = 1, 'V04 已确认充值无法入账');

SELECT deposit_status INTO @final_status FROM deposit_order WHERE deposit_no = 'DPT-V04-001';
CALL p_assert(@final_status = 'CREDITED', 'V04 最终状态错误');

ROLLBACK;

SELECT 'V04 PASS 确认数门控' AS result;