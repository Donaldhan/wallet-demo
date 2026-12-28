-- =============================================================================
-- CEX 自托管钱包 / 机构级数字资产托管平台
-- 01 资产配置域（Asset Domain）+ 钱包域（Wallet Domain）
-- 数据库：MySQL 8.0  字符集：utf8mb4 / utf8mb4_0900_ai_ci
--
-- 约定：
--   1. 金额统一使用 DECIMAL(38,0) 存储“链上原始最小单位”（BTC=satoshi /
--      ETH=wei / SOL=lamport / Token=最小精度单位），禁止 DOUBLE/FLOAT/字符串运算。
--   2. 链引用统一使用 chain_code（稳定业务标识），避免跨域 JOIN 依赖自增主键。
--   3. 不使用跨表外键约束：各域后续可独立拆库，完整性由应用层 + 唯一约束 + 验证脚本保证。
--   4. 所有关键对象均带 version / lock_version 或条件更新语义，支撑乐观锁与 CAS。
-- =============================================================================

SET NAMES utf8mb4;

CREATE DATABASE IF NOT EXISTS cex_custody
    DEFAULT CHARACTER SET utf8mb4
    COLLATE utf8mb4_0900_ai_ci;

USE cex_custody;

DROP TABLE IF EXISTS wallet_address_asset;
DROP TABLE IF EXISTS wallet_address;
DROP TABLE IF EXISTS wallet;
DROP TABLE IF EXISTS wallet_domain;
DROP TABLE IF EXISTS chain_asset;
DROP TABLE IF EXISTS asset;
DROP TABLE IF EXISTS blockchain_network;

-- -----------------------------------------------------------------------------
-- 1. blockchain_network 区块链网络
--    作用：描述一条独立区块链网络的扫描方式、确认策略与最终性机制。
-- -----------------------------------------------------------------------------
CREATE TABLE blockchain_network (
    id                BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '主键 ID',
    chain_code        VARCHAR(32)     NOT NULL                COMMENT '链编码：BTC/ETH/SOL，全局唯一业务标识',
    chain_name        VARCHAR(128)    NOT NULL                COMMENT '链名称',
    network_type      VARCHAR(32)     NOT NULL DEFAULT 'MAINNET' COMMENT '网络类型：MAINNET 主网 / TESTNET 测试网',
    evm_chain_id      VARCHAR(64)              DEFAULT NULL   COMMENT 'EVM chainId，非 EVM 链为 NULL，用于防跨链重放',
    native_asset_id   BIGINT UNSIGNED NOT NULL                COMMENT '原生资产 ID，关联 asset.id',
    confirm_blocks    INT             NOT NULL DEFAULT 0      COMMENT '默认入账确认数：BTC 为区块数，SOL 为槽位数',
    finality_type     VARCHAR(32)     NOT NULL DEFAULT 'BLOCK_DEPTH' COMMENT '最终性类型：BLOCK_DEPTH 区块深度 / FINALIZED 链级最终性',
    address_format    VARCHAR(32)     NOT NULL DEFAULT 'BASE58' COMMENT '地址格式：BASE58/BECH32/HEX/BASE58_ED25519，用于地址校验',
    scan_mode         VARCHAR(32)     NOT NULL DEFAULT 'BLOCK_SCAN' COMMENT '扫描模式：BLOCK_SCAN 区块扫描 / LOG_SCAN 日志扫描 / RPC_SIGNATURE 签名拉取',
    status            VARCHAR(32)     NOT NULL DEFAULT 'ENABLED' COMMENT '状态：ENABLED 启用 / DISABLED 停用',
    created_at        DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '创建时间',
    updated_at        DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3) COMMENT '更新时间',
    PRIMARY KEY (id),
    UNIQUE KEY uk_chain_code (chain_code)
) ENGINE = InnoDB COMMENT = '区块链网络配置';

-- -----------------------------------------------------------------------------
-- 2. asset 业务资产
--    作用：业务视角的资产定义（BTC/ETH/SOL/USDT/USDC），与链无关。
-- -----------------------------------------------------------------------------
CREATE TABLE asset (
    id           BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '主键 ID',
    asset_code   VARCHAR(32)     NOT NULL                COMMENT '资产编码：BTC/ETH/SOL/USDT/USDC，业务唯一',
    asset_name   VARCHAR(128)    NOT NULL                COMMENT '资产名称',
    asset_type   VARCHAR(32)     NOT NULL                COMMENT '资产类型：NATIVE 原生币 / STABLECOIN 稳定币 / WRAPPED 映射资产',
    decimals     INT             NOT NULL                COMMENT '业务展示精度（BTC=8/ETH=18/SOL=9/USDT=6）',
    status       VARCHAR(32)     NOT NULL DEFAULT 'ENABLED' COMMENT '状态：ENABLED 启用 / DISABLED 停用',
    created_at   DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '创建时间',
    updated_at   DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3) COMMENT '更新时间',
    PRIMARY KEY (id),
    UNIQUE KEY uk_asset_code (asset_code)
) ENGINE = InnoDB COMMENT = '业务资产定义（链无关）';

-- -----------------------------------------------------------------------------
-- 3. chain_asset 链上资产实例
--    作用：同一业务资产在不同链上的发行实例，例如 ETH-ERC20 USDT 与 SOL-SPL USDT。
--          同时承载充值/提币开关与最小金额限制。
-- -----------------------------------------------------------------------------
CREATE TABLE chain_asset (
    id                    BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '主键 ID',
    chain_code            VARCHAR(32)     NOT NULL                COMMENT '所属链编码',
    asset_id              BIGINT UNSIGNED NOT NULL                COMMENT '业务资产 ID，关联 asset.id',
    contract_address      VARCHAR(128)    NOT NULL DEFAULT 'NATIVE' COMMENT '合约地址；原生资产固定为 NATIVE',
    token_standard        VARCHAR(32)              DEFAULT NULL   COMMENT 'Token 标准：ERC20/SPL/BRC20，原生资产为 NULL',
    is_native             TINYINT(1)      NOT NULL DEFAULT 0      COMMENT '是否原生资产：1 是 / 0 否',
    decimals              INT             NOT NULL                COMMENT '链上精度，转账金额按此精度换算原始单位',
    min_deposit_amount    DECIMAL(38, 0)  NOT NULL DEFAULT 0      COMMENT '最小充值金额（原始单位），低于该值不入账',
    min_withdraw_amount   DECIMAL(38, 0)  NOT NULL DEFAULT 0      COMMENT '最小提币金额（原始单位）',
    withdraw_fee_fixed    DECIMAL(38, 0)  NOT NULL DEFAULT 0      COMMENT '固定提币手续费（原始单位），按资产配置',
    confirm_blocks_override INT                   DEFAULT NULL   COMMENT '确认数覆盖值；NULL 表示继承 blockchain_network.confirm_blocks',
    deposit_enabled       TINYINT(1)      NOT NULL DEFAULT 1      COMMENT '充值开关：1 开启 / 0 关闭',
    withdraw_enabled      TINYINT(1)      NOT NULL DEFAULT 1      COMMENT '提币开关：1 开启 / 0 关闭',
    status                VARCHAR(32)     NOT NULL DEFAULT 'ENABLED' COMMENT '状态：ENABLED 启用 / DISABLED 停用',
    created_at            DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '创建时间',
    updated_at            DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3) COMMENT '更新时间',
    PRIMARY KEY (id),
    UNIQUE KEY uk_chain_asset (chain_code, asset_id),
    UNIQUE KEY uk_chain_contract (chain_code, contract_address),
    KEY idx_asset (asset_id)
) ENGINE = InnoDB COMMENT = '链上资产实例（资产 × 链）';

-- -----------------------------------------------------------------------------
-- 4. wallet_domain 钱包安全域
--    作用：热/温/冷/恢复等安全域的顶层划分，决定密钥域、网络区、审批策略。
-- -----------------------------------------------------------------------------
CREATE TABLE wallet_domain (
    id             BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '主键 ID',
    domain_code    VARCHAR(64)     NOT NULL                COMMENT '安全域编码，全局唯一，如 DOM-HOT',
    domain_name    VARCHAR(128)    NOT NULL                COMMENT '安全域名称',
    domain_type    VARCHAR(32)     NOT NULL                COMMENT '域类型：DEPOSIT/HOT/WARM/COLD/RECOVERY',
    security_level INT             NOT NULL                COMMENT '安全等级：数值越大越严格（1-5），用于审批路由',
    region_code    VARCHAR(32)     NOT NULL                COMMENT '部署区域编码，如 ap-east-1',
    network_zone   VARCHAR(32)     NOT NULL DEFAULT 'BIZ' COMMENT '网络区：BIZ 业务网 / CHAIN 链接入网 / SIGN 签名网 / OFFLINE 离线区',
    status         VARCHAR(32)     NOT NULL DEFAULT 'ENABLED' COMMENT '状态：ENABLED/DISABLED',
    created_at     DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '创建时间',
    updated_at     DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3) COMMENT '更新时间',
    PRIMARY KEY (id),
    UNIQUE KEY uk_domain_code (domain_code)
) ENGINE = InnoDB COMMENT = '钱包安全域（热/温/冷/恢复）';

-- -----------------------------------------------------------------------------
-- 5. wallet 钱包实例
--    作用：一个钱包实例 = 一条链 + 一个安全域 + 一套密钥集，例如 ETH-HOT-001。
--          热钱包同一链可存在多个实例，实现资产隔离与并行交易。
-- -----------------------------------------------------------------------------
CREATE TABLE wallet (
    id                BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '主键 ID',
    wallet_code       VARCHAR(64)     NOT NULL                COMMENT '钱包编码，全局唯一，如 W-ETH-HOT-001',
    wallet_name       VARCHAR(128)    NOT NULL                COMMENT '钱包名称',
    domain_id         BIGINT UNSIGNED NOT NULL                COMMENT '所属安全域 ID，关联 wallet_domain.id',
    chain_code        VARCHAR(32)     NOT NULL                COMMENT '所属链编码',
    wallet_type       VARCHAR(32)     NOT NULL                COMMENT '钱包类型：DEPOSIT/HOT/WARM/COLD/RECOVERY',
    wallet_purpose    VARCHAR(32)     NOT NULL DEFAULT 'GENERAL' COMMENT '用途：GENERAL/COLLECTION 归集/LIQUIDITY 流动性/OPERATIONAL 运营/SETTLEMENT 结算',
    key_set_id        BIGINT UNSIGNED          DEFAULT NULL   COMMENT '绑定的密钥集 ID，关联 key_set.id；密钥元数据与钱包分域存放',
    derivation_path   VARCHAR(256)             DEFAULT NULL   COMMENT 'HD 派生基础路径，如 m/44''/60''/0''',
    max_balance       DECIMAL(38, 0)           DEFAULT NULL   COMMENT '钱包资产上限（原始单位），超限触发资金调拨',
    min_balance       DECIMAL(38, 0)           DEFAULT NULL   COMMENT '钱包资产下限（原始单位），低于触发补充',
    address_count     BIGINT          NOT NULL DEFAULT 0      COMMENT '已分配地址数量，用于派生索引连续性校验',
    wallet_status     VARCHAR(32)     NOT NULL                COMMENT '钱包状态：ACTIVE/FROZEN/RETIRED',
    version           BIGINT          NOT NULL DEFAULT 0      COMMENT '乐观锁版本号，用于并发配置变更',
    created_at        DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '创建时间',
    updated_at        DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3) COMMENT '更新时间',
    PRIMARY KEY (id),
    UNIQUE KEY uk_wallet_code (wallet_code),
    KEY idx_domain_chain (domain_id, chain_code),
    KEY idx_chain_type (chain_code, wallet_type)
) ENGINE = InnoDB COMMENT = '钱包实例（链 + 安全域 + 密钥集）';

-- -----------------------------------------------------------------------------
-- 6. wallet_address 钱包地址
--    作用：用户充值地址（HD 派生，user_id 非空）与平台地址（user_id 为空）。
--          地址是链上收款主体，一个地址可支持多个资产（见 wallet_address_asset）。
-- -----------------------------------------------------------------------------
CREATE TABLE wallet_address (
    id               BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '主键 ID',
    wallet_id        BIGINT UNSIGNED NOT NULL                COMMENT '所属钱包 ID，关联 wallet.id',
    user_id          BIGINT UNSIGNED          DEFAULT NULL   COMMENT '归属用户 ID；平台地址为 NULL',
    chain_code       VARCHAR(32)     NOT NULL                COMMENT '所属链编码',
    address          VARCHAR(256)    NOT NULL                COMMENT '链上地址字符串',
    address_index    BIGINT                   DEFAULT NULL   COMMENT 'HD 派生索引，用于地址重建与追溯',
    derivation_path  VARCHAR(256)             DEFAULT NULL   COMMENT '完整派生路径，如 m/44''/60''/0''/0/12',
    address_type     VARCHAR(32)     NOT NULL                COMMENT '地址类型：DEPOSIT 充值/CHANGE 找零/HOT/WARM/COLD',
    key_version      INT             NOT NULL DEFAULT 1      COMMENT '派生时使用的密钥版本，支持密钥轮换追溯',
    address_status   VARCHAR(32)     NOT NULL                COMMENT '地址状态：ACTIVE/DISABLED/RETIRED',
    created_at       DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '创建时间',
    updated_at       DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3) COMMENT '更新时间',
    PRIMARY KEY (id),
    UNIQUE KEY uk_chain_address (chain_code, address),
    UNIQUE KEY uk_wallet_index (wallet_id, address_index),
    UNIQUE KEY uk_user_chain_type (user_id, chain_code, address_type),
    KEY idx_user_chain (user_id, chain_code)
) ENGINE = InnoDB COMMENT = '钱包地址（用户充值地址 / 平台地址）';

-- -----------------------------------------------------------------------------
-- 7. wallet_address_asset 地址支持资产
--    作用：一个地址支持哪些链上资产。ETH 地址同时支持 ETH/USDT/USDC，
--          不需要为每种资产重复创建地址记录。
-- -----------------------------------------------------------------------------
CREATE TABLE wallet_address_asset (
    id         BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '主键 ID',
    address_id BIGINT UNSIGNED NOT NULL                COMMENT '地址 ID，关联 wallet_address.id',
    asset_id   BIGINT UNSIGNED NOT NULL                COMMENT '资产 ID，关联 asset.id',
    is_enabled TINYINT(1)      NOT NULL DEFAULT 1      COMMENT '是否启用该资产：1 是 / 0 否',
    created_at DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '创建时间',
    PRIMARY KEY (id),
    UNIQUE KEY uk_address_asset (address_id, asset_id),
    KEY idx_asset (asset_id)
) ENGINE = InnoDB COMMENT = '地址支持的资产清单';