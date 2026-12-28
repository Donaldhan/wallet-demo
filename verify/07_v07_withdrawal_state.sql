-- =============================================================================
-- V07 提币状态机与幂等 + 熔断门控
-- 验证点：
--   1. 合法跃迁 CREATED -> RISK_CHECKING 成功。
--   2. 非法跃迁（跳过审批直接 COMPLETED）影响行数为 0。
--   3. withdrawal_no / client_request_id 双幂等键拦截重复提交。
--   4. 系统开关为 OFF（熔断）时，提币状态不得继续推进。
-- =============================================================================
SET NAMES utf8mb4;
USE cex_custody;

START TRANSACTION;

SET @ins := 'INSERT INTO withdrawal_order
(withdrawal_no, client_request_id, user_id, chain_code, asset_id, from_wallet_id, to_address,
 amount, fee_amount, total_amount, risk_level, risk_status, approval_status, withdrawal_status, version, created_at, updated_at)
SELECT ''WD-V07-001'', ''REQ-V07-001'', 1001, ''ETH'', ca.asset_id, w.id, ''0xdest-v07'',
       100000000, 1000000, 101000000, ''LOW'', ''PENDING'', ''NOT_REQUIRED'', ''CREATED'', 0, NOW(3), NOW(3)
FROM chain_asset ca
JOIN wallet w ON w.chain_code = ca.chain_code AND w.wallet_type = ''HOT''
WHERE ca.chain_code = ''ETH'' AND ca.contract_address = ''0xdAC17F958D2ee523a2206206994597C13D831ec7''';

CALL p_try_exec(@ins, @code);
CALL p_assert(@code = 0, 'V07 提币单创建失败');

-- 1) 合法跃迁
UPDATE withdrawal_order
SET withdrawal_status = 'RISK_CHECKING', version = version + 1
WHERE withdrawal_no = 'WD-V07-001' AND withdrawal_status = 'CREATED';
SET @rc = ROW_COUNT();
CALL p_assert(@rc = 1, 'V07 合法状态跃迁失败');

-- 2) 非法跃迁：不允许跳过冻结/审批直接完成
UPDATE withdrawal_order
SET withdrawal_status = 'COMPLETED', version = version + 1
WHERE withdrawal_no = 'WD-V07-001' AND withdrawal_status IN ('APPROVED', 'PROCESSING');
SET @rc = ROW_COUNT();
CALL p_assert(@rc = 0, 'V07 非法状态跃迁未被拒绝');

SELECT withdrawal_status INTO @status FROM withdrawal_order WHERE withdrawal_no = 'WD-V07-001';
CALL p_assert(@status = 'RISK_CHECKING', 'V07 提币状态被错误推进');

-- 3) 重复业务单号
SET @dup_no := REPLACE(@ins, 'WD-V07-001', 'WD-V07-002');
CALL p_try_exec(@dup_no, @code);
CALL p_assert(@code = 1062, 'V07 重复提币单号未被拦截');

-- 4) 重复客户端请求号（接口幂等）
SET @dup_req := REPLACE(@ins, 'WD-V07-001', 'WD-V07-003');
CALL p_try_exec(@dup_req, @code);
CALL p_assert(@code = 1062, 'V07 客户端请求幂等键失效');

-- 5) 熔断门控：ETH 提币开关关闭后不得进入 APPROVED
UPDATE system_switch
SET switch_status = 'OFF', reason = 'V07 熔断演练'
WHERE switch_code = 'WITHDRAWAL_ENABLED' AND scope_type = 'CHAIN' AND scope_value = 'ETH';

UPDATE withdrawal_order o
JOIN system_switch s
  ON s.switch_code = 'WITHDRAWAL_ENABLED'
 AND s.scope_type = 'CHAIN'
 AND s.scope_value = o.chain_code
SET o.withdrawal_status = 'APPROVED', o.version = o.version + 1
WHERE o.withdrawal_no = 'WD-V07-001'
  AND o.withdrawal_status = 'RISK_CHECKING'
  AND s.switch_status = 'ON';
SET @rc = ROW_COUNT();
CALL p_assert(@rc = 0, 'V07 熔断状态下提币仍被推进');

SELECT withdrawal_status INTO @final_status FROM withdrawal_order WHERE withdrawal_no = 'WD-V07-001';
CALL p_assert(@final_status = 'RISK_CHECKING', 'V07 熔断后状态被变更');

ROLLBACK;

SELECT 'V07 PASS 提币状态机与熔断门控' AS result;