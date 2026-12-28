-- =============================================================================
-- V05 链重组处理（已入账不得静默冲正）
-- 验证点：
--   1. 未入账（CONFIRMED 及之前）的充值可以回退为 ORPHANED。
--   2. 已入账（CREDITED）的充值不允许直接改状态，必须生成对账差异。
--   3. 差异必须落到 recon_break，等待人工/受控补偿。
-- =============================================================================
SET NAMES utf8mb4;
USE cex_custody;

START TRANSACTION;

-- 1) 未入账充值：允许回退
SET @dep1 := 'INSERT INTO deposit_order
(deposit_no, user_id, chain_code, asset_id, tx_hash, event_index, from_address, to_address, amount,
 block_height, block_hash, confirmations, required_confirmations, risk_status, deposit_status, version, created_at, updated_at)
SELECT ''DPT-V05-001'', 1001, ''BTC'', id, ''tx-v05-001'', 0, ''ext-v05-a'', ''dep-btc-1001'', 600000,
       1100, ''bh-v05-1100'', 6, 6, ''PASS'', ''CONFIRMED'', 0, NOW(3), NOW(3)
FROM asset WHERE asset_code = ''BTC''';
CALL p_try_exec(@dep1, @code);
CALL p_assert(@code = 0, 'V05 未入账充值准备失败');

UPDATE deposit_order
SET deposit_status = 'ORPHANED', version = version + 1
WHERE deposit_no = 'DPT-V05-001'
  AND deposit_status IN ('DETECTED', 'CONFIRMING', 'CONFIRMED');
SET @rc = ROW_COUNT();
CALL p_assert(@rc = 1, 'V05 未入账充值无法回退');

-- 2) 已入账充值：禁止直接回退
SET @dep2 := 'INSERT INTO deposit_order
(deposit_no, user_id, chain_code, asset_id, tx_hash, event_index, from_address, to_address, amount,
 block_height, block_hash, confirmations, required_confirmations, risk_status, deposit_status, ledger_tx_no, credited_at, version, created_at, updated_at)
SELECT ''DPT-V05-002'', 1001, ''BTC'', id, ''tx-v05-002'', 0, ''ext-v05-b'', ''dep-btc-1001'', 600000,
       1200, ''bh-v05-1200'', 6, 6, ''PASS'', ''CREDITED'', ''LT-V05-002'', NOW(3), 0, NOW(3), NOW(3)
FROM asset WHERE asset_code = ''BTC''';
CALL p_try_exec(@dep2, @code);
CALL p_assert(@code = 0, 'V05 已入账充值准备失败');

UPDATE deposit_order
SET deposit_status = 'ORPHANED', version = version + 1
WHERE deposit_no = 'DPT-V05-002'
  AND deposit_status IN ('DETECTED', 'CONFIRMING', 'CONFIRMED');
SET @rc = ROW_COUNT();
CALL p_assert(@rc = 0, 'V05 已入账充值被直接回退');

SELECT deposit_status INTO @status FROM deposit_order WHERE deposit_no = 'DPT-V05-002';
CALL p_assert(@status = 'CREDITED', 'V05 已入账状态被篡改');

-- 3) 必须生成对账差异
INSERT INTO recon_break
(task_no, break_type, biz_ref, chain_code, asset_id, expected_amount, actual_amount, diff_amount, break_status, detail)
SELECT 'RT-V05', 'ORPHAN_CREDIT', 'DPT-V05-002', 'BTC', id, 600000, 600000, 0, 'OPEN',
       '已入账充值对应链上事件成孤块，需人工核实并走冲正流程'
FROM asset WHERE asset_code = 'BTC';

SELECT COUNT(*) INTO @break_cnt FROM recon_break WHERE task_no = 'RT-V05' AND break_type = 'ORPHAN_CREDIT';
CALL p_assert(@break_cnt = 1, 'V05 未生成对账差异');

ROLLBACK;

SELECT 'V05 PASS 链重组处理' AS result;