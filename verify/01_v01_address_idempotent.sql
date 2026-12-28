-- =============================================================================
-- V01 充值地址分配幂等
-- 验证点：
--   1. 同一用户 + 同一链 + 同类型地址只能有一条记录（uk_user_chain_type）。
--   2. 重复申请必须返回首次分配的地址，不能被覆盖。
--   3. 平台地址（user_id 为 NULL）不受用户唯一键约束影响。
-- =============================================================================
SET NAMES utf8mb4;
USE cex_custody;

START TRANSACTION;

CALL p_alloc_deposit_address(9001, 'BTC', 'dep-btc-9001', 9001, @addr1);
CALL p_assert(@addr1 = 'dep-btc-9001', 'V01 首次分配地址失败');

-- 第二次用不同地址申请，业务上必须保持首次地址
CALL p_alloc_deposit_address(9001, 'BTC', 'dep-btc-9001-other', 9001, @addr2);
CALL p_assert(@addr2 = 'dep-btc-9001', 'V01 重复申请覆盖了原地址');

SELECT COUNT(*) INTO @cnt FROM wallet_address
WHERE user_id = 9001 AND chain_code = 'BTC' AND address_type = 'DEPOSIT';
CALL p_assert(@cnt = 1, 'V01 同一用户同链出现多个充值地址');

-- 不同用户应分配不同地址
CALL p_alloc_deposit_address(9002, 'BTC', 'dep-btc-9002', 9002, @addr3);
CALL p_assert(@addr3 = 'dep-btc-9002', 'V01 新用户地址分配失败');

-- 平台地址（热/温/冷）每链 3 个，共 9 个，不受用户唯一键影响
SELECT COUNT(*) INTO @platform_cnt FROM wallet_address WHERE user_id IS NULL AND address_type IN ('HOT', 'WARM', 'COLD');
CALL p_assert(@platform_cnt = 9, 'V01 平台地址数量异常');

ROLLBACK;

SELECT 'V01 PASS 充值地址分配幂等' AS result;