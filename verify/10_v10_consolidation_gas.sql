-- =============================================================================
-- V10 归集 Gas Funding 前置校验
-- 验证点：
--   1. 充值地址有 Token 余额但 Gas 为 0 时，归集不得进入 READY_TO_SIGN。
--   2. 必须先进入 WAITING_GAS，并生成 GAS_FUNDING 订单。
--   3. Gas 补充完成后才允许进入 READY_TO_SIGN。
--   4. 未就绪的归集不得产生签名请求。
-- =============================================================================
SET NAMES utf8mb4;
USE cex_custody;

START TRANSACTION;

-- 1) 创建 Token 归集任务（100 USDT）
INSERT INTO consolidation_order
(consolidation_no, chain_code, asset_id, order_type, source_wallet_id, source_address,
 target_wallet_id, target_address, amount, fee_amount, consolidation_status)
SELECT 'CONS-V10-001', 'ETH', ca.asset_id, 'CONSOLIDATION', sw.id, 'dep-eth-1001',
       tw.id, 'warm-eth-addr-001', 100000000, 0, 'CHECKING_FEE'
FROM chain_asset ca
JOIN wallet sw ON sw.chain_code = 'ETH' AND sw.wallet_type = 'DEPOSIT'
JOIN wallet tw ON tw.wallet_code = 'W-ETH-WARM-001'
WHERE ca.chain_code = 'ETH' AND ca.contract_address = '0xdAC17F958D2ee523a2206206994597C13D831ec7';

-- 2) 来源地址快照：Token 100，Gas 0
INSERT INTO wallet_balance_snapshot
(wallet_id, chain_code, asset_id, snapshot_type, onchain_balance, internal_balance, in_flight_amount, gas_balance, snapshot_at)
SELECT w.id, 'ETH', ca.asset_id, 'ONCHAIN', 100000000, 0, 0, 0, NOW(3)
FROM wallet w
JOIN chain_asset ca ON ca.chain_code = 'ETH' AND ca.contract_address = '0xdAC17F958D2ee523a2206206994597C13D831ec7'
WHERE w.wallet_code = 'W-ETH-DEPOSIT';

-- 3) 无 Gas 时不得进入待签名（条件更新必须 0 行）
UPDATE consolidation_order o
JOIN wallet_balance_snapshot s
  ON s.wallet_id = o.source_wallet_id
 AND s.asset_id = o.asset_id
 AND s.snapshot_type = 'ONCHAIN'
SET o.consolidation_status = 'READY_TO_SIGN'
WHERE o.consolidation_no = 'CONS-V10-001'
  AND o.consolidation_status = 'CHECKING_FEE'
  AND (o.order_type = 'GAS_FUNDING' OR s.gas_balance > 0);
SET @rc = ROW_COUNT();
CALL p_assert(@rc = 0, 'V10 无 Gas 仍进入待签名状态');

-- 4) 进入 WAITING_GAS
UPDATE consolidation_order
SET consolidation_status = 'WAITING_GAS'
WHERE consolidation_no = 'CONS-V10-001' AND consolidation_status = 'CHECKING_FEE';
SET @rc = ROW_COUNT();
CALL p_assert(@rc = 1, 'V10 无法进入 WAITING_GAS');

SELECT consolidation_status INTO @status FROM consolidation_order WHERE consolidation_no = 'CONS-V10-001';
CALL p_assert(@status = 'WAITING_GAS', 'V10 状态错误');

-- 5) Gas Funding 订单（温钱包 -> 充值地址补充 ETH）
INSERT INTO consolidation_order
(consolidation_no, chain_code, asset_id, order_type, source_wallet_id, source_address,
 target_wallet_id, target_address, amount, fee_amount, gas_fund_amount, consolidation_status)
SELECT 'CONS-V10-GAS', 'ETH', eth.id, 'GAS_FUNDING', tw.id, 'warm-eth-addr-001',
       sw.id, 'dep-eth-1001', 500000000000000, 21000, 500000000000000, 'SUCCESS'
FROM asset eth
JOIN wallet tw ON tw.wallet_code = 'W-ETH-WARM-001'
JOIN wallet sw ON sw.wallet_code = 'W-ETH-DEPOSIT'
WHERE eth.asset_code = 'ETH';

UPDATE wallet_balance_snapshot
SET gas_balance = 500000000000000
WHERE wallet_id = (SELECT id FROM wallet WHERE wallet_code = 'W-ETH-DEPOSIT')
  AND snapshot_type = 'ONCHAIN';

-- 6) Gas 就绪后才能进入待签名
UPDATE consolidation_order o
JOIN wallet_balance_snapshot s
  ON s.wallet_id = o.source_wallet_id
 AND s.asset_id = o.asset_id
 AND s.snapshot_type = 'ONCHAIN'
SET o.consolidation_status = 'READY_TO_SIGN'
WHERE o.consolidation_no = 'CONS-V10-001'
  AND o.consolidation_status = 'WAITING_GAS'
  AND (o.order_type = 'GAS_FUNDING' OR s.gas_balance > 0);
SET @rc = ROW_COUNT();
CALL p_assert(@rc = 1, 'V10 补充 Gas 后仍无法进入待签名');

-- 7) 未就绪的归集不得存在签名请求
SELECT COUNT(*) INTO @sign_cnt FROM sign_request WHERE business_order_id = 'CONS-V10-001';
CALL p_assert(@sign_cnt = 0, 'V10 归集已产生签名请求');

SELECT consolidation_status INTO @gas_status FROM consolidation_order WHERE consolidation_no = 'CONS-V10-GAS';
CALL p_assert(@gas_status = 'SUCCESS', 'V10 Gas 补充单状态错误');

ROLLBACK;

SELECT 'V10 PASS 归集 Gas Funding 前置校验' AS result;