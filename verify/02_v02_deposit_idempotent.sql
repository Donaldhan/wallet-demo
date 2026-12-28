-- =============================================================================
-- V02 充值事件幂等（重复扫描只能入账一次）
-- 验证点：
--   1. deposit_order 唯一键 (chain_code, tx_hash, event_index, asset_id) 拦截重复入账。
--   2. 换一个订单号重复处理同一链上事件，仍被唯一键拦截。
--   3. deposit_event 原始事件表同样不可重复写入。
-- =============================================================================
SET NAMES utf8mb4;
USE cex_custody;

START TRANSACTION;

SET @dep_sql := 'INSERT INTO deposit_order
(deposit_no, user_id, chain_code, asset_id, tx_hash, event_index, from_address, to_address, amount,
 block_height, block_hash, confirmations, required_confirmations, risk_status, deposit_status, version, created_at, updated_at)
SELECT ''DPT-V02-001'', 1001, ''BTC'', id, ''tx-v02-001'', 1, ''ext-v02-addr'', ''dep-btc-1001'', 300000,
       800, ''bh-v02-800'', 6, 6, ''PASS'', ''CONFIRMED'', 0, NOW(3), NOW(3)
FROM asset WHERE asset_code = ''BTC''';

CALL p_try_exec(@dep_sql, @code);
CALL p_assert(@code = 0, 'V02 首次充值订单写入失败');

-- 同一链上事件，不同订单号（模拟重复扫描 / 重复消费）
SET @dup_sql := REPLACE(@dep_sql, 'DPT-V02-001', 'DPT-V02-002');
CALL p_try_exec(@dup_sql, @code);
CALL p_assert(@code = 1062, 'V02 重复链上事件未被唯一键拦截');

SELECT COUNT(*) INTO @cnt FROM deposit_order
WHERE chain_code = 'BTC' AND tx_hash = 'tx-v02-001' AND event_index = 1;
CALL p_assert(@cnt = 1, 'V02 同一链上事件产生多笔充值订单');

-- 原始事件表唯一性
SET @evt_sql := 'INSERT INTO deposit_event
(chain_code, block_height, block_hash, tx_hash, event_index, event_type, from_address, to_address, asset_id, amount, event_status)
SELECT ''BTC'', 800, ''bh-v02-800'', ''tx-v02-001'', 1, ''NATIVE_TRANSFER'', ''ext-v02-addr'', ''dep-btc-1001'', id, 300000, ''CONFIRMED''
FROM asset WHERE asset_code = ''BTC''';

CALL p_try_exec(@evt_sql, @code);
CALL p_assert(@code = 0, 'V02 原始事件写入失败');

CALL p_try_exec(@evt_sql, @code);
CALL p_assert(@code = 1062, 'V02 原始事件重复写入未被拦截');

-- 同一交易内多个事件可分别入账（event_index 区分）
SET @evt2_sql := REPLACE(@evt_sql, ', 1, ''NATIVE_TRANSFER''', ', 2, ''NATIVE_TRANSFER''');
CALL p_try_exec(@evt2_sql, @code);
CALL p_assert(@code = 0, 'V02 同一交易不同事件下标被误拦截');

ROLLBACK;

SELECT 'V02 PASS 充值事件幂等' AS result;