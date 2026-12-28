-- =============================================================================
-- V08 BTC UTXO 原子锁定（并发安全）
-- 验证点：
--   1. 条件更新（CAS）首次锁定影响行数 = 1。
--   2. 同一 UTXO 被第二个任务重复锁定时影响行数 = 0，且锁定方不被覆盖。
--   3. 不同 UTXO 可被并行锁定。
--   4. (txid, vout) 唯一键防止同一 UTXO 重复入库。
-- =============================================================================
SET NAMES utf8mb4;
USE cex_custody;

START TRANSACTION;

INSERT INTO wallet_utxo (wallet_id, chain_code, txid, vout, address, amount, block_height, utxo_status, lock_version)
SELECT w.id, 'BTC', 'utxotx-v08-a', 0, 'hot-btc-addr-001', 10000000, 700, 'AVAILABLE', 0
FROM wallet w WHERE w.wallet_code = 'W-BTC-HOT-001';

INSERT INTO wallet_utxo (wallet_id, chain_code, txid, vout, address, amount, block_height, utxo_status, lock_version)
SELECT w.id, 'BTC', 'utxotx-v08-b', 0, 'hot-btc-addr-001', 20000000, 701, 'AVAILABLE', 0
FROM wallet w WHERE w.wallet_code = 'W-BTC-HOT-001';

-- 重复入库同一 UTXO 必须被唯一键拦截
SET @dup_utxo := 'INSERT INTO wallet_utxo (wallet_id, chain_code, txid, vout, address, amount, block_height, utxo_status, lock_version)
SELECT id, ''BTC'', ''utxotx-v08-a'', 0, ''hot-btc-addr-001'', 10000000, 700, ''AVAILABLE'', 0
FROM wallet WHERE wallet_code = ''W-BTC-HOT-001''';
CALL p_try_exec(@dup_utxo, @code);
CALL p_assert(@code = 1062, 'V08 同一 UTXO 重复入库未被拦截');

SELECT id INTO @u1 FROM wallet_utxo WHERE txid = 'utxotx-v08-a' AND vout = 0;
SELECT id INTO @u2 FROM wallet_utxo WHERE txid = 'utxotx-v08-b' AND vout = 0;

-- 1) 归集任务 A 锁定 UTXO-1
UPDATE wallet_utxo
SET utxo_status = 'LOCKED', locked_by = 'CONS-V08-01', lock_version = lock_version + 1
WHERE id = @u1 AND utxo_status = 'AVAILABLE';
SET @rc = ROW_COUNT();
CALL p_assert(@rc = 1, 'V08 UTXO 首次锁定失败');

-- 2) 归集任务 B 尝试锁定同一 UTXO
UPDATE wallet_utxo
SET utxo_status = 'LOCKED', locked_by = 'CONS-V08-02', lock_version = lock_version + 1
WHERE id = @u1 AND utxo_status = 'AVAILABLE';
SET @rc = ROW_COUNT();
CALL p_assert(@rc = 0, 'V08 同一 UTXO 被重复锁定');

SELECT locked_by, lock_version INTO @locker, @lock_ver FROM wallet_utxo WHERE id = @u1;
CALL p_assert(@locker = 'CONS-V08-01', 'V08 UTXO 锁定方被覆盖');
CALL p_assert_eq(@lock_ver, 1, 'V08 UTXO 版本号异常');

-- 3) 另一任务可锁定不同 UTXO
UPDATE wallet_utxo
SET utxo_status = 'LOCKED', locked_by = 'CONS-V08-02', lock_version = lock_version + 1
WHERE id = @u2 AND utxo_status = 'AVAILABLE';
SET @rc = ROW_COUNT();
CALL p_assert(@rc = 1, 'V08 不同 UTXO 无法并行锁定');

-- 4) 锁定后方可推进为花费中，且必须校验锁定方
UPDATE wallet_utxo
SET utxo_status = 'PENDING_SPEND', lock_version = lock_version + 1
WHERE id = @u1 AND utxo_status = 'LOCKED' AND locked_by = 'CONS-V08-01';
SET @rc = ROW_COUNT();
CALL p_assert(@rc = 1, 'V08 锁定方无法推进 UTXO 状态');

UPDATE wallet_utxo
SET utxo_status = 'PENDING_SPEND', lock_version = lock_version + 1
WHERE id = @u2 AND utxo_status = 'LOCKED' AND locked_by = 'CONS-V08-01';
SET @rc = ROW_COUNT();
CALL p_assert(@rc = 0, 'V08 非锁定方也能推进 UTXO 状态');

ROLLBACK;

SELECT 'V08 PASS BTC UTXO 原子锁定' AS result;