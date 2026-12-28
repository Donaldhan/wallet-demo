-- =============================================================================
-- V11 签名授权绑定与防重放
-- 验证点：
--   1. 授权摘要 / 钱包 / 策略版本 / 有效期与交易意图完全一致时才允许签名。
--   2. 交易摘要被篡改（金额或地址变化）后授权立即失效。
--   3. 授权一次性使用，二次使用影响行数为 0。
--   4. 过期授权不可使用。
-- =============================================================================
SET NAMES utf8mb4;
USE cex_custody;

START TRANSACTION;

-- 1) 交易意图：100 USDT 提到 0xdest-v11
INSERT INTO transaction_intent
(intent_id, business_type, business_order_id, wallet_id, chain_code, asset_id, from_address, to_address,
 amount, max_fee, transaction_type, contract_address, transaction_digest, policy_version, intent_status)
SELECT 'INT-V11-001', 'WITHDRAWAL', 'WD-V11-001', w.id, 'ETH', ca.asset_id, 'hot-eth-addr-001', '0xdest-v11',
       100000000, 3000000, 'TOKEN_TRANSFER', ca.contract_address, 'digest-v11-ok', 1, 'APPROVED'
FROM wallet w
JOIN chain_asset ca ON ca.chain_code = 'ETH' AND ca.contract_address = '0xdAC17F958D2ee523a2206206994597C13D831ec7'
WHERE w.wallet_code = 'W-ETH-HOT-001';

-- 2) 审批单：审批的正是该摘要
INSERT INTO transaction_approval
(approval_id, intent_id, business_order_id, transaction_digest, policy_id, approval_status,
 required_approvers, approved_count, expires_at)
SELECT 'APR-V11-001', 'INT-V11-001', 'WD-V11-001', 'digest-v11-ok', p.id, 'APPROVED', 1, 1,
       DATE_ADD(NOW(3), INTERVAL 1 HOUR)
FROM signing_policy p
WHERE p.policy_code = 'POL-HOT-ETH-WITHDRAWAL' AND p.policy_version = 1;

INSERT INTO transaction_approval_record (approval_id, approver_id, approval_action, approved_digest, comment)
VALUES ('APR-V11-001', 'approver-01', 'APPROVE', 'digest-v11-ok', '金额与地址核对一致');

-- 3) 一次性授权
INSERT INTO signing_authorization
(authorization_id, intent_id, wallet_id, transaction_digest, policy_version, approval_id, authorization_status, expires_at)
SELECT 'AUTH-V11-001', 'INT-V11-001', w.id, 'digest-v11-ok', 1, 'APR-V11-001', 'ISSUED',
       DATE_ADD(NOW(3), INTERVAL 10 MINUTE)
FROM wallet w WHERE w.wallet_code = 'W-ETH-HOT-001';

CALL p_check_sign_binding('INT-V11-001', 'AUTH-V11-001', @ok);
CALL p_assert(@ok = 1, 'V11 合法授权绑定校验失败');

-- 4) 摘要被篡改：金额 100 -> 1000
UPDATE transaction_intent
SET amount = 1000000000, transaction_digest = 'digest-v11-tampered'
WHERE intent_id = 'INT-V11-001';

CALL p_check_sign_binding('INT-V11-001', 'AUTH-V11-001', @ok);
CALL p_assert(@ok = 0, 'V11 摘要不一致仍通过校验');

-- 还原后重新可用
UPDATE transaction_intent
SET amount = 100000000, transaction_digest = 'digest-v11-ok'
WHERE intent_id = 'INT-V11-001';
CALL p_check_sign_binding('INT-V11-001', 'AUTH-V11-001', @ok);
CALL p_assert(@ok = 1, 'V11 还原后授权不可用');

-- 5) 地址被篡改：签名摘要必须随之变化
UPDATE transaction_intent SET to_address = '0xattacker-v11' WHERE intent_id = 'INT-V11-001';
UPDATE transaction_intent SET transaction_digest = 'digest-v11-newaddr' WHERE intent_id = 'INT-V11-001';
CALL p_check_sign_binding('INT-V11-001', 'AUTH-V11-001', @ok);
CALL p_assert(@ok = 0, 'V11 收款地址变更后授权仍有效');
UPDATE transaction_intent
SET to_address = '0xdest-v11', transaction_digest = 'digest-v11-ok'
WHERE intent_id = 'INT-V11-001';

-- 6) 授权一次性使用
CALL p_use_authorization('AUTH-V11-001', @rc);
CALL p_assert(@rc = 1, 'V11 首次使用授权失败');
CALL p_use_authorization('AUTH-V11-001', @rc);
CALL p_assert(@rc = 0, 'V11 授权被重复使用');

CALL p_check_sign_binding('INT-V11-001', 'AUTH-V11-001', @ok);
CALL p_assert(@ok = 0, 'V11 已使用授权仍通过绑定校验');

-- 7) 过期授权不可使用
INSERT INTO signing_authorization
(authorization_id, intent_id, wallet_id, transaction_digest, policy_version, approval_id, authorization_status, expires_at)
SELECT 'AUTH-V11-002', 'INT-V11-001', w.id, 'digest-v11-ok', 1, 'APR-V11-001', 'ISSUED',
       DATE_SUB(NOW(3), INTERVAL 1 MINUTE)
FROM wallet w WHERE w.wallet_code = 'W-ETH-HOT-001';

CALL p_check_sign_binding('INT-V11-001', 'AUTH-V11-002', @ok);
CALL p_assert(@ok = 0, 'V11 过期授权仍通过校验');

CALL p_use_authorization('AUTH-V11-002', @rc);
CALL p_assert(@rc = 0, 'V11 过期授权被消费');

-- 8) 策略版本不一致时必须重新授权
INSERT INTO signing_authorization
(authorization_id, intent_id, wallet_id, transaction_digest, policy_version, approval_id, authorization_status, expires_at)
SELECT 'AUTH-V11-003', 'INT-V11-001', w.id, 'digest-v11-ok', 2, 'APR-V11-001', 'ISSUED',
       DATE_ADD(NOW(3), INTERVAL 10 MINUTE)
FROM wallet w WHERE w.wallet_code = 'W-ETH-HOT-001';

CALL p_check_sign_binding('INT-V11-001', 'AUTH-V11-003', @ok);
CALL p_assert(@ok = 0, 'V11 策略版本不一致仍通过校验');

ROLLBACK;

SELECT 'V11 PASS 签名授权绑定与防重放' AS result;