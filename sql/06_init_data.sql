-- =============================================================================
-- CEX 自托管钱包 / 机构级数字资产托管平台
-- 06 初始数据（Initial Data）
--
-- 覆盖：3 条链 / 5 种资产 / 7 个链上资产实例 / 5 个安全域 / 12 个密钥集
--       12 个钱包实例 / 平台与用户地址 / 15 条签名策略 / 复式记账科目与期初账
--       归集策略 / 白名单 / 额度窗口 / 系统开关 / 扫描游标
--
-- 说明：期初余额通过 ADJUSTMENT 账本事务入账，保证
--       account_balance = 该科目分录净额 的不变式从第一天起成立。
-- =============================================================================

SET NAMES utf8mb4;
USE cex_custody;

-- -----------------------------------------------------------------------------
-- 1. 业务资产
-- -----------------------------------------------------------------------------
INSERT INTO asset (asset_code, asset_name, asset_type, decimals, status) VALUES
('BTC',  'Bitcoin',        'NATIVE',     8,  'ENABLED'),
('ETH',  'Ethereum',       'NATIVE',     18, 'ENABLED'),
('SOL',  'Solana',         'NATIVE',     9,  'ENABLED'),
('USDT', 'Tether USD',     'STABLECOIN', 6,  'ENABLED'),
('USDC', 'USD Coin',       'STABLECOIN', 6,  'ENABLED');

SET @a_btc  := (SELECT id FROM asset WHERE asset_code = 'BTC');
SET @a_eth  := (SELECT id FROM asset WHERE asset_code = 'ETH');
SET @a_sol  := (SELECT id FROM asset WHERE asset_code = 'SOL');
SET @a_usdt := (SELECT id FROM asset WHERE asset_code = 'USDT');
SET @a_usdc := (SELECT id FROM asset WHERE asset_code = 'USDC');

-- -----------------------------------------------------------------------------
-- 2. 区块链网络
--    BTC：区块深度确认；ETH：以 Finalized 为准；SOL：以 Finalized 槽位为准
-- -----------------------------------------------------------------------------
INSERT INTO blockchain_network
(chain_code, chain_name, network_type, evm_chain_id, native_asset_id, confirm_blocks, finality_type, address_format, scan_mode, status) VALUES
('BTC', 'Bitcoin',  'MAINNET', NULL, @a_btc, 6,  'BLOCK_DEPTH', 'BECH32',         'BLOCK_SCAN',    'ENABLED'),
('ETH', 'Ethereum', 'MAINNET', '1',  @a_eth, 64, 'FINALIZED',   'HEX',            'LOG_SCAN',      'ENABLED'),
('SOL', 'Solana',   'MAINNET', NULL, @a_sol, 32, 'FINALIZED',   'BASE58_ED25519', 'RPC_SIGNATURE', 'ENABLED');

-- -----------------------------------------------------------------------------
-- 3. 链上资产实例
--    金额均为原始最小单位：BTC=satoshi，ETH=wei，SOL=lamport，USDT/USDC=1e-6
-- -----------------------------------------------------------------------------
INSERT INTO chain_asset
(chain_code, asset_id, contract_address, token_standard, is_native, decimals,
 min_deposit_amount, min_withdraw_amount, withdraw_fee_fixed, confirm_blocks_override,
 deposit_enabled, withdraw_enabled, status) VALUES
('BTC', @a_btc,  'NATIVE',  NULL,    1, 8,  50000,                100000,                20000,                NULL, 1, 1, 'ENABLED'),
('ETH', @a_eth,  'NATIVE',  NULL,    1, 18, 1000000000000000,     5000000000000000,      500000000000000,      NULL, 1, 1, 'ENABLED'),
('ETH', @a_usdt, '0xdAC17F958D2ee523a2206206994597C13D831ec7', 'ERC20', 0, 6, 1000000, 10000000, 1000000, 12, 1, 1, 'ENABLED'),
('ETH', @a_usdc, '0xA0b86991c6218b36c1d19D4a2e9Eb0cE3606eB48', 'ERC20', 0, 6, 1000000, 10000000, 1000000, 12, 1, 1, 'ENABLED'),
('SOL', @a_sol,  'NATIVE',  NULL,    1, 9,  10000000,             20000000,              5000000,              NULL, 1, 1, 'ENABLED'),
('SOL', @a_usdt, 'Es9vMFrzaCERmJfrF4H2FYD4KCoNkY11McCe8BenwNYB', 'SPL', 0, 6, 1000000, 10000000, 1000000, 32, 1, 1, 'ENABLED'),
('SOL', @a_usdc, 'EPjFWdd5AufqSSqeM2qN1xzybapC8G4wEGGkZwyTDt1v', 'SPL', 0, 6, 1000000, 10000000, 1000000, 32, 1, 1, 'ENABLED');

-- -----------------------------------------------------------------------------
-- 4. 钱包安全域（五层：充值 / 热 / 温 / 冷 / 恢复）
-- -----------------------------------------------------------------------------
INSERT INTO wallet_domain (domain_code, domain_name, domain_type, security_level, region_code, network_zone, status) VALUES
('DOM-DEPOSIT',  '充值地址域', 'DEPOSIT',  2, 'ap-east-1', 'BIZ',   'ENABLED'),
('DOM-HOT',      '热钱包域',   'HOT',      3, 'ap-east-1', 'SIGN',  'ENABLED'),
('DOM-WARM',     '温钱包域',   'WARM',     4, 'ap-east-1', 'SIGN',  'ENABLED'),
('DOM-COLD',     '冷钱包域',   'COLD',     5, 'ap-east-1', 'OFFLINE', 'ENABLED'),
('DOM-RECOVERY', '恢复钱包域', 'RECOVERY', 5, 'eu-west-1', 'OFFLINE', 'ENABLED');

-- -----------------------------------------------------------------------------
-- 5. 密钥集：每条链 × 每个安全域独立密钥域
--    BTC/ETH：secp256k1 ECDSA，BIP32 派生；SOL：Ed25519 EdDSA，SLIP-0010 派生
--    热/温钱包 2-of-3 MPC；冷钱包 3-of-5 离线签名
-- -----------------------------------------------------------------------------
INSERT INTO key_set
(key_set_code, chain_code, algorithm, curve_name, key_type, derivation_scheme,
 threshold_m, participant_n, public_key, key_version, key_status)
SELECT CONCAT('KS-', c.chain_code, '-', t.tier),
       c.chain_code,
       CASE WHEN c.chain_code = 'SOL' THEN 'EDDSA' ELSE 'ECDSA' END,
       CASE WHEN c.chain_code = 'SOL' THEN 'ED25519' ELSE 'SECP256K1' END,
       CASE WHEN t.tier = 'COLD' THEN 'OFFLINE' ELSE 'MPC' END,
       CASE WHEN c.chain_code = 'SOL' THEN 'SLIP0010' ELSE 'BIP32' END,
       CASE WHEN t.tier = 'COLD' THEN 3 ELSE 2 END,
       CASE WHEN t.tier = 'COLD' THEN 5 ELSE 3 END,
       NULL, 1, 'ACTIVE'
FROM (SELECT 'BTC' AS chain_code UNION ALL SELECT 'ETH' UNION ALL SELECT 'SOL') c
CROSS JOIN (SELECT 'DEPOSIT' AS tier UNION ALL SELECT 'HOT' UNION ALL SELECT 'WARM' UNION ALL SELECT 'COLD') t;

-- 参与方：每个密钥集 n 个参与方，跨区域 + 独立 HSM 引用
INSERT INTO key_participant
(key_set_id, participant_code, security_domain, region_code, hsm_cluster_id, hsm_key_reference, participant_status)
SELECT ks.id,
       CONCAT(ks.key_set_code, '-P', p.n),
       CONCAT('SD-', p.n),
       CASE p.n WHEN 1 THEN 'ap-east-1' WHEN 2 THEN 'eu-west-1' WHEN 3 THEN 'us-east-1'
                WHEN 4 THEN 'ap-south-1' ELSE 'sa-east-1' END,
       CONCAT('HSM-CLUSTER-', p.n),
       CONCAT('hsm://', LOWER(ks.key_set_code), '/participant-', p.n),
       'READY'
FROM key_set ks
JOIN (SELECT 1 AS n UNION ALL SELECT 2 UNION ALL SELECT 3 UNION ALL SELECT 4 UNION ALL SELECT 5) p
  ON p.n <= ks.participant_n;

-- 密钥生成仪式记录（DKG 已完成，用于审计追溯）
INSERT INTO key_ceremony
(ceremony_id, key_set_id, ceremony_type, participant_count, threshold_m, ceremony_status, initiated_by, approved_by, started_at, completed_at)
SELECT CONCAT('CER-DKG-', ks.key_set_code), ks.id, 'DKG', ks.participant_n, ks.threshold_m,
       'SUCCESS', 'key-admin-01', 'sec-officer-a,sec-officer-b', NOW(3), NOW(3)
FROM key_set ks;

-- -----------------------------------------------------------------------------
-- 6. 钱包实例：每条链 4 个钱包（充值域 / 热 / 温 / 冷）
-- -----------------------------------------------------------------------------
INSERT INTO wallet
(wallet_code, wallet_name, domain_id, chain_code, wallet_type, wallet_purpose, key_set_id,
 derivation_path, max_balance, min_balance, address_count, wallet_status)
SELECT CONCAT('W-', c.chain_code, '-', t.tier, CASE WHEN t.tier = 'DEPOSIT' THEN '' ELSE '-001' END),
       CONCAT(d.domain_name, '-', c.chain_code),
       d.id, c.chain_code, t.tier,
       CASE t.tier WHEN 'DEPOSIT' THEN 'GENERAL' WHEN 'HOT' THEN 'LIQUIDITY'
                   WHEN 'WARM' THEN 'COLLECTION' ELSE 'GENERAL' END,
       ks.id,
       CASE c.chain_code WHEN 'BTC' THEN 'm/84''/0''/0'''
                         WHEN 'ETH' THEN 'm/44''/60''/0'''
                         ELSE 'm/44''/501''/0''' END,
       CASE WHEN t.tier = 'HOT' AND c.chain_code = 'BTC' THEN 500000000
            WHEN t.tier = 'HOT' AND c.chain_code = 'ETH' THEN 2000000000000000000000
            WHEN t.tier = 'HOT' AND c.chain_code = 'SOL' THEN 200000000000000
            ELSE NULL END,
       CASE WHEN t.tier = 'HOT' AND c.chain_code = 'BTC' THEN 50000000
            WHEN t.tier = 'HOT' AND c.chain_code = 'ETH' THEN 200000000000000000000
            WHEN t.tier = 'HOT' AND c.chain_code = 'SOL' THEN 20000000000000
            ELSE NULL END,
       0, 'ACTIVE'
FROM (SELECT 'BTC' AS chain_code UNION ALL SELECT 'ETH' UNION ALL SELECT 'SOL') c
CROSS JOIN (SELECT 'DEPOSIT' AS tier UNION ALL SELECT 'HOT' UNION ALL SELECT 'WARM' UNION ALL SELECT 'COLD') t
JOIN wallet_domain d ON d.domain_type = t.tier
JOIN key_set ks ON ks.key_set_code = CONCAT('KS-', c.chain_code, '-', t.tier) AND ks.key_version = 1;

-- -----------------------------------------------------------------------------
-- 7. 平台地址（热/温/冷各一个主地址，user_id 为空）
-- -----------------------------------------------------------------------------
INSERT INTO wallet_address
(wallet_id, user_id, chain_code, address, address_index, derivation_path, address_type, key_version, address_status)
SELECT w.id, NULL, w.chain_code,
       CONCAT(LOWER(w.wallet_type), '-', LOWER(w.chain_code), '-addr-001'),
       0, w.derivation_path, w.wallet_type, 1, 'ACTIVE'
FROM wallet w
WHERE w.wallet_type IN ('HOT', 'WARM', 'COLD');

-- 用户充值地址（每个用户每条链独立地址，HD 派生索引从 1 开始）
INSERT INTO wallet_address
(wallet_id, user_id, chain_code, address, address_index, derivation_path, address_type, key_version, address_status)
SELECT w.id, u.uid, w.chain_code,
       CONCAT('dep-', LOWER(w.chain_code), '-', u.uid),
       u.idx,
       CONCAT(w.derivation_path, '/0/', u.idx),
       'DEPOSIT', 1, 'ACTIVE'
FROM wallet w
JOIN (SELECT 1001 AS uid, 1 AS idx UNION ALL SELECT 1002, 2) u
WHERE w.wallet_type = 'DEPOSIT';

-- 地址支持资产：同一地址支持该链下全部资产（ETH 地址同时支持 ETH/USDT/USDC）
INSERT INTO wallet_address_asset (address_id, asset_id, is_enabled)
SELECT wa.id, ca.asset_id, 1
FROM wallet_address wa
JOIN chain_asset ca ON ca.chain_code = wa.chain_code;

UPDATE wallet w
SET w.address_count = (SELECT COUNT(*) FROM wallet_address wa WHERE wa.wallet_id = w.id);

-- -----------------------------------------------------------------------------
-- 8. 签名策略（四层策略中的钱包级 + 资产级 + 交易级限额）
-- -----------------------------------------------------------------------------
INSERT INTO signing_policy
(policy_code, wallet_domain_id, chain_code, business_type, single_tx_limit, hourly_limit,
 daily_limit, require_approval, approval_threshold, policy_version, policy_status, effective_at)
SELECT CONCAT('POL-', r.domain_type, '-', c.chain_code, '-', r.business_type),
       d.id, c.chain_code, r.business_type,
       c.base_unit * r.factor,
       c.base_unit * r.factor * 5,
       c.base_unit * r.factor * 20,
       r.require_approval, r.approval_threshold, 1, 'ACTIVE', NOW(3)
FROM (SELECT 'BTC' AS chain_code, 500000000 AS base_unit
      UNION ALL SELECT 'ETH', 100000000000000000000
      UNION ALL SELECT 'SOL', 10000000000000) c
CROSS JOIN (SELECT 'HOT'  AS domain_type, 'WITHDRAWAL'    AS business_type, 1   AS factor, 0 AS require_approval, 0 AS approval_threshold
            UNION ALL SELECT 'WARM', 'CONSOLIDATION',   20,  1, 1
            UNION ALL SELECT 'WARM', 'REFILL',          10,  1, 2
            UNION ALL SELECT 'WARM', 'COLD_TRANSFER',   50,  1, 3
            UNION ALL SELECT 'COLD', 'COLD_TRANSFER',   100, 1, 3) r
JOIN wallet_domain d ON d.domain_type = r.domain_type;

-- -----------------------------------------------------------------------------
-- 9. 归集策略：充值地址 → 温钱包；Token 归集必须检查 Gas
-- -----------------------------------------------------------------------------
INSERT INTO consolidation_policy
(policy_code, chain_code, asset_id, source_wallet_type, target_wallet_id, min_amount,
 fee_ratio_bp, require_gas_check, schedule_cron, policy_status)
SELECT CONCAT('CP-', ca.chain_code, '-', a.asset_code), ca.chain_code, ca.asset_id, 'DEPOSIT', w.id,
       ca.min_deposit_amount * 10, 10,
       CASE WHEN ca.is_native = 1 THEN 0 ELSE 1 END,
       '0 */10 * * * ?', 'ACTIVE'
FROM chain_asset ca
JOIN asset a ON a.id = ca.asset_id
JOIN wallet w ON w.chain_code = ca.chain_code AND w.wallet_type = 'WARM';

-- -----------------------------------------------------------------------------
-- 10. 提币白名单（含冷静期语义：PENDING_COOLING 不生效）
-- -----------------------------------------------------------------------------
INSERT INTO withdrawal_whitelist (user_id, chain_code, address, address_tag, wl_status, effective_at) VALUES
(1001, 'ETH', '0xWl1001EthAddress0000000000000000000001', NULL, 'ACTIVE',          NOW(3)),
(1001, 'BTC', 'bc1qwl1001btcaddress0000000000000000001',  NULL, 'ACTIVE',          NOW(3)),
(1002, 'ETH', '0xWl1002EthAddress0000000000000000000002', NULL, 'PENDING_COOLING', DATE_ADD(NOW(3), INTERVAL 24 HOUR));

-- -----------------------------------------------------------------------------
-- 11. 提币额度窗口（热钱包 × 链上资产 × 小时/日）
-- -----------------------------------------------------------------------------
INSERT INTO withdrawal_quota_usage (wallet_id, chain_code, asset_id, quota_scope, window_start, used_amount, tx_count)
SELECT w.id, ca.chain_code, ca.asset_id, s.scope,
       CASE s.scope WHEN 'HOURLY' THEN DATE_FORMAT(NOW(3), '%Y-%m-%d %H:00:00')
                    ELSE DATE_FORMAT(NOW(3), '%Y-%m-%d 00:00:00') END,
       0, 0
FROM wallet w
JOIN chain_asset ca ON ca.chain_code = w.chain_code
CROSS JOIN (SELECT 'HOURLY' AS scope UNION ALL SELECT 'DAILY') s
WHERE w.wallet_type = 'HOT';

-- -----------------------------------------------------------------------------
-- 12. 复式记账科目
--     平台科目：充值暂记 / 平台钱包资产 / 提币清算 / 归集在途 / 提币在途 / 手续费收入
-- -----------------------------------------------------------------------------
INSERT INTO ledger_account (account_no, account_name, account_type, owner_type, user_id, chain_code, asset_id, account_status)
SELECT CONCAT('P:SUSPENSE:', ca.chain_code, ':', a.asset_code),
       CONCAT('充值暂记-', ca.chain_code, '-', a.asset_code),
       'PLATFORM_DEPOSIT_SUSPENSE', 'PLATFORM', NULL, ca.chain_code, ca.asset_id, 'ENABLED'
FROM chain_asset ca JOIN asset a ON a.id = ca.asset_id;

INSERT INTO ledger_account (account_no, account_name, account_type, owner_type, user_id, chain_code, asset_id, account_status)
SELECT CONCAT('P:WALLET:', ca.chain_code, ':', a.asset_code),
       CONCAT('平台钱包资产-', ca.chain_code, '-', a.asset_code),
       'PLATFORM_WALLET_ASSET', 'PLATFORM', NULL, ca.chain_code, ca.asset_id, 'ENABLED'
FROM chain_asset ca JOIN asset a ON a.id = ca.asset_id;

INSERT INTO ledger_account (account_no, account_name, account_type, owner_type, user_id, chain_code, asset_id, account_status)
SELECT CONCAT('P:CLEARING:', ca.chain_code, ':', a.asset_code),
       CONCAT('提币清算-', ca.chain_code, '-', a.asset_code),
       'PLATFORM_WITHDRAW_CLEARING', 'PLATFORM', NULL, ca.chain_code, ca.asset_id, 'ENABLED'
FROM chain_asset ca JOIN asset a ON a.id = ca.asset_id;

INSERT INTO ledger_account (account_no, account_name, account_type, owner_type, user_id, chain_code, asset_id, account_status)
SELECT CONCAT('P:CONSOL:', ca.chain_code, ':', a.asset_code),
       CONCAT('归集在途-', ca.chain_code, '-', a.asset_code),
       'CONSOLIDATION_IN_FLIGHT', 'PLATFORM', NULL, ca.chain_code, ca.asset_id, 'ENABLED'
FROM chain_asset ca JOIN asset a ON a.id = ca.asset_id;

INSERT INTO ledger_account (account_no, account_name, account_type, owner_type, user_id, chain_code, asset_id, account_status)
SELECT CONCAT('P:WDRAWL:', ca.chain_code, ':', a.asset_code),
       CONCAT('提币在途-', ca.chain_code, '-', a.asset_code),
       'WITHDRAWAL_IN_FLIGHT', 'PLATFORM', NULL, ca.chain_code, ca.asset_id, 'ENABLED'
FROM chain_asset ca JOIN asset a ON a.id = ca.asset_id;

INSERT INTO ledger_account (account_no, account_name, account_type, owner_type, user_id, chain_code, asset_id, account_status)
SELECT CONCAT('P:FEE:', a.asset_code), CONCAT('手续费收入-', a.asset_code),
       'FEE_INCOME', 'PLATFORM', NULL, NULL, a.id, 'ENABLED'
FROM asset a;

-- 用户科目：演示用户 1001/1002 的 BTC、ETH-USDT 可用/冻结科目
SET @ca_btc      := (SELECT id FROM chain_asset WHERE chain_code = 'BTC' AND is_native = 1);
SET @ca_eth_usdt := (SELECT id FROM chain_asset WHERE chain_code = 'ETH' AND contract_address = '0xdAC17F958D2ee523a2206206994597C13D831ec7');

INSERT INTO ledger_account (account_no, account_name, account_type, owner_type, user_id, chain_code, asset_id, account_status)
SELECT CONCAT(u.uid, ':', ca.chain_code, ':', a.asset_code, ':', t.suffix),
       CONCAT('用户', u.uid, '-', ca.chain_code, '-', a.asset_code, '-', t.label),
       t.account_type, 'USER', u.uid, ca.chain_code, ca.asset_id, 'ENABLED'
FROM (SELECT 1001 AS uid UNION ALL SELECT 1002) u
CROSS JOIN (SELECT 'AVA' AS suffix, '可用' AS label, 'USER_AVAILABLE' AS account_type
            UNION ALL SELECT 'FRZ', '冻结', 'USER_FROZEN') t
JOIN (SELECT @ca_btc AS ca_id UNION ALL SELECT @ca_eth_usdt) x ON x.ca_id IS NOT NULL
JOIN chain_asset ca ON ca.id = x.ca_id
JOIN asset a ON a.id = ca.asset_id;

-- -----------------------------------------------------------------------------
-- 13. 科目余额初始化（全部为 0）
-- -----------------------------------------------------------------------------
INSERT INTO account_balance (account_id, asset_id, total_amount, frozen_amount, version)
SELECT id, asset_id, 0, 0, 0 FROM ledger_account;

-- -----------------------------------------------------------------------------
-- 14. 期初账：通过 ADJUSTMENT 账本事务注入演示余额，保持借贷平衡
--     用户 1001：1 BTC / 1000 USDT；用户 1002：500 USDT
-- -----------------------------------------------------------------------------
INSERT INTO ledger_transaction
(ledger_tx_no, biz_type, biz_id, chain_code, asset_id, entry_count, debit_total, credit_total, tx_status, posted_at) VALUES
('LT-SEED-0001', 'ADJUSTMENT', 'SEED-BTC-1001',  'BTC', @a_btc,  2, 100000000,  100000000,  'POSTED', NOW(3)),
('LT-SEED-0002', 'ADJUSTMENT', 'SEED-USDT-1001', 'ETH', @a_usdt, 3, 1500000000, 1500000000, 'POSTED', NOW(3));

INSERT INTO ledger_entry (ledger_transaction_id, ledger_tx_no, account_id, account_no, direction, amount, remark)
SELECT lt.id, lt.ledger_tx_no, la.id, la.account_no, 'DEBIT', 100000000, '期初平台钱包资产-BTC'
FROM ledger_transaction lt JOIN ledger_account la ON la.account_no = 'P:WALLET:BTC:BTC'
WHERE lt.ledger_tx_no = 'LT-SEED-0001';

INSERT INTO ledger_entry (ledger_transaction_id, ledger_tx_no, account_id, account_no, direction, amount, remark)
SELECT lt.id, lt.ledger_tx_no, la.id, la.account_no, 'CREDIT', 100000000, '期初用户可用-BTC'
FROM ledger_transaction lt JOIN ledger_account la ON la.account_no = '1001:BTC:BTC:AVA'
WHERE lt.ledger_tx_no = 'LT-SEED-0001';

INSERT INTO ledger_entry (ledger_transaction_id, ledger_tx_no, account_id, account_no, direction, amount, remark)
SELECT lt.id, lt.ledger_tx_no, la.id, la.account_no, 'DEBIT', 1500000000, '期初平台钱包资产-USDT'
FROM ledger_transaction lt JOIN ledger_account la ON la.account_no = 'P:WALLET:ETH:USDT'
WHERE lt.ledger_tx_no = 'LT-SEED-0002';

INSERT INTO ledger_entry (ledger_transaction_id, ledger_tx_no, account_id, account_no, direction, amount, remark)
SELECT lt.id, lt.ledger_tx_no, la.id, la.account_no, 'CREDIT', 1000000000, '期初用户1001可用-USDT'
FROM ledger_transaction lt JOIN ledger_account la ON la.account_no = '1001:ETH:USDT:AVA'
WHERE lt.ledger_tx_no = 'LT-SEED-0002';

INSERT INTO ledger_entry (ledger_transaction_id, ledger_tx_no, account_id, account_no, direction, amount, remark)
SELECT lt.id, lt.ledger_tx_no, la.id, la.account_no, 'CREDIT', 500000000, '期初用户1002可用-USDT'
FROM ledger_transaction lt JOIN ledger_account la ON la.account_no = '1002:ETH:USDT:AVA'
WHERE lt.ledger_tx_no = 'LT-SEED-0002';

-- 科目余额与期初分录保持一致
UPDATE account_balance b JOIN ledger_account a ON a.id = b.account_id
SET b.total_amount = 100000000, b.version = b.version + 1
WHERE a.account_no IN ('1001:BTC:BTC:AVA', 'P:WALLET:BTC:BTC');

UPDATE account_balance b JOIN ledger_account a ON a.id = b.account_id
SET b.total_amount = 1500000000, b.version = b.version + 1
WHERE a.account_no = 'P:WALLET:ETH:USDT';

UPDATE account_balance b JOIN ledger_account a ON a.id = b.account_id
SET b.total_amount = 1000000000, b.version = b.version + 1
WHERE a.account_no = '1001:ETH:USDT:AVA';

UPDATE account_balance b JOIN ledger_account a ON a.id = b.account_id
SET b.total_amount = 500000000, b.version = b.version + 1
WHERE a.account_no = '1002:ETH:USDT:AVA';

-- -----------------------------------------------------------------------------
-- 15. 系统开关（分级熔断：默认开启业务，关闭状态代表已熔断）
-- -----------------------------------------------------------------------------
INSERT INTO system_switch (switch_code, switch_name, scope_type, scope_value, switch_status, reason, updated_by) VALUES
('DEPOSIT_CREDIT_ENABLED',    '充值入账开关',   'GLOBAL', '*',   'ON', '初始化开启', 'bootstrap'),
('WITHDRAWAL_ENABLED',        '提币开关',       'GLOBAL', '*',   'ON', '初始化开启', 'bootstrap'),
('CONSOLIDATION_ENABLED',     '自动归集开关',   'GLOBAL', '*',   'ON', '初始化开启', 'bootstrap'),
('SIGNING_ENABLED',           '签名服务开关',   'GLOBAL', '*',   'ON', '初始化开启', 'bootstrap'),
('HOT_WALLET_REFILL_ENABLED', '热钱包补充开关', 'GLOBAL', '*',   'ON', '初始化开启', 'bootstrap'),
('WITHDRAWAL_ENABLED',        'BTC 提币开关',   'CHAIN',  'BTC', 'ON', '初始化开启', 'bootstrap'),
('WITHDRAWAL_ENABLED',        'ETH 提币开关',   'CHAIN',  'ETH', 'ON', '初始化开启', 'bootstrap'),
('WITHDRAWAL_ENABLED',        'SOL 提币开关',   'CHAIN',  'SOL', 'ON', '初始化开启', 'bootstrap');

-- -----------------------------------------------------------------------------
-- 16. 扫描游标初始化
-- -----------------------------------------------------------------------------
INSERT INTO chain_scan_checkpoint
(chain_code, scanner_id, scan_type, latest_scanned_height, latest_confirmed_height, latest_finalized_height, cursor_value, checkpoint_status)
VALUES
('BTC', 'scanner-btc-01', 'BLOCK',     0, 0, 0, NULL, 'RUNNING'),
('ETH', 'scanner-eth-01', 'LOG',       0, 0, 0, NULL, 'RUNNING'),
('SOL', 'scanner-sol-01', 'SIGNATURE', 0, 0, 0, NULL, 'RUNNING');