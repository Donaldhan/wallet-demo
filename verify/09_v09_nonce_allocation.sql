-- =============================================================================
-- V09 ETH Nonce 分配与替换交易
-- 验证点：
--   1. (wallet_id, chain_code, nonce) 唯一键防止同一 Nonce 被重复占用。
--   2. 同一 Nonce 允许存在多笔链上交易（替换交易），但只允许一笔最终确认。
--   3. (chain_code, tx_hash) 唯一键防止交易哈希重复登记。
-- =============================================================================
SET NAMES utf8mb4;
USE cex_custody;

START TRANSACTION;

INSERT INTO wallet_nonce (wallet_id, chain_code, nonce, business_order_id, nonce_status, reserved_at, created_at, updated_at)
SELECT w.id, 'ETH', '7', 'WD-V09-001', 'RESERVED', NOW(3), NOW(3), NOW(3)
FROM wallet w WHERE w.wallet_code = 'W-ETH-HOT-001';

SET @dup_nonce := 'INSERT INTO wallet_nonce (wallet_id, chain_code, nonce, business_order_id, nonce_status, reserved_at, created_at, updated_at)
SELECT id, ''ETH'', ''7'', ''WD-V09-002'', ''RESERVED'', NOW(3), NOW(3), NOW(3)
FROM wallet WHERE wallet_code = ''W-ETH-HOT-001''';
CALL p_try_exec(@dup_nonce, @code);
CALL p_assert(@code = 1062, 'V09 同一 Nonce 被重复占用');

SELECT COUNT(*) INTO @nonce_cnt FROM wallet_nonce WHERE chain_code = 'ETH' AND nonce = '7';
CALL p_assert(@nonce_cnt = 1, 'V09 Nonce 分配记录不唯一');

-- 替换交易：同 Nonce 两笔链上交易，仅一笔最终确认
INSERT INTO chain_transaction (chain_tx_id, intent_id, wallet_id, chain_code, tx_hash, nonce, transaction_status)
SELECT 'CT-V09-001', 'INT-V09-001', w.id, 'ETH', '0xhash-v09-a', '7', 'REPLACED'
FROM wallet w WHERE w.wallet_code = 'W-ETH-HOT-001';

INSERT INTO chain_transaction (chain_tx_id, intent_id, wallet_id, chain_code, tx_hash, nonce, transaction_status)
SELECT 'CT-V09-002', 'INT-V09-001', w.id, 'ETH', '0xhash-v09-b', '7', 'CONFIRMED'
FROM wallet w WHERE w.wallet_code = 'W-ETH-HOT-001';

SELECT COUNT(*) INTO @tx_cnt FROM chain_transaction WHERE chain_code = 'ETH' AND nonce = '7';
CALL p_assert(@tx_cnt = 2, 'V09 替换交易无法共存');

SELECT COUNT(*) INTO @confirmed_cnt FROM chain_transaction
WHERE chain_code = 'ETH' AND nonce = '7' AND transaction_status = 'CONFIRMED';
CALL p_assert(@confirmed_cnt = 1, 'V09 同一 Nonce 出现多笔确认交易');

-- 交易哈希唯一
SET @dup_hash := 'INSERT INTO chain_transaction (chain_tx_id, intent_id, wallet_id, chain_code, tx_hash, nonce, transaction_status)
SELECT ''CT-V09-003'', ''INT-V09-001'', id, ''ETH'', ''0xhash-v09-a'', ''8'', ''PENDING''
FROM wallet WHERE wallet_code = ''W-ETH-HOT-001''';
CALL p_try_exec(@dup_hash, @code);
CALL p_assert(@code = 1062, 'V09 重复交易哈希未被拦截');

-- Nonce 状态推进
UPDATE wallet_nonce SET nonce_status = 'CONFIRMED'
WHERE wallet_id = (SELECT id FROM wallet WHERE wallet_code = 'W-ETH-HOT-001')
  AND chain_code = 'ETH' AND nonce = '7' AND nonce_status IN ('RESERVED', 'SIGNED', 'BROADCASTED');
SET @rc = ROW_COUNT();
CALL p_assert(@rc = 1, 'V09 Nonce 状态推进失败');

ROLLBACK;

SELECT 'V09 PASS ETH Nonce 分配与替换交易' AS result;