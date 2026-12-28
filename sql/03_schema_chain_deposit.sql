-- =============================================================================
-- CEX 自托管钱包 / 机构级数字资产托管平台
-- 03 链上交易域（Chain Transaction）+ 链资源域（Chain Resource）+ 充值域（Deposit）
--
-- 关键不变式：
--   1. 充值唯一键 = (chain_code, tx_hash, event_index, asset_id)，重复扫描只能入账一次。
--   2. 入账状态（deposit_order）与区块扫描状态（chain_scan_checkpoint）分离。
--   3. 业务订单与链上交易 1:N，支持 ETH 同 Nonce 替换、BTC RBF、重试。
--   4. UTXO / Nonce / Blockhash 分别建模，生命周期与并发控制方式完全不同。
-- =============================================================================

SET NAMES utf8mb4;
USE cex_custody;

DROP TABLE IF EXISTS wallet_blockhash;
DROP TABLE IF EXISTS wallet_nonce;
DROP TABLE IF EXISTS wallet_utxo;
DROP TABLE IF EXISTS transaction_broadcast_attempt;
DROP TABLE IF EXISTS chain_transaction;
DROP TABLE IF EXISTS deposit_order;
DROP TABLE IF EXISTS deposit_event;
DROP TABLE IF EXISTS chain_scan_checkpoint;

-- -----------------------------------------------------------------------------
-- 1. chain_scan_checkpoint 扫描游标
--    作用：持久化每链每扫描器的扫描进度，支持断点续扫、重复扫描、历史补扫。
-- -----------------------------------------------------------------------------
CREATE TABLE chain_scan_checkpoint (
    id                      BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '主键 ID',
    chain_code              VARCHAR(32)     NOT NULL                COMMENT '链编码',
    scanner_id              VARCHAR(64)     NOT NULL                COMMENT '扫描器实例标识，多节点冗余时区分',
    scan_type               VARCHAR(32)     NOT NULL DEFAULT 'BLOCK' COMMENT '扫描类型：BLOCK 区块/LOG 日志/SIGNATURE 交易签名',
    latest_scanned_height   BIGINT          NOT NULL DEFAULT 0      COMMENT '已扫描到的高度（或槽位）',
    latest_confirmed_height BIGINT          NOT NULL DEFAULT 0      COMMENT '已确认高度',
    latest_finalized_height BIGINT          NOT NULL DEFAULT 0      COMMENT '已最终化高度',
    cursor_value            VARCHAR(256)             DEFAULT NULL   COMMENT '附加游标（如 SOL 最后一笔签名），用于断点续扫',
    checkpoint_status       VARCHAR(32)     NOT NULL DEFAULT 'RUNNING' COMMENT '状态：RUNNING/PAUSED/ERROR',
    updated_at              DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3) COMMENT '更新时间',
    created_at              DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '创建时间',
    PRIMARY KEY (id),
    UNIQUE KEY uk_chain_scanner (chain_code, scanner_id, scan_type)
) ENGINE = InnoDB COMMENT = '区块扫描游标与断点';

-- -----------------------------------------------------------------------------
-- 2. deposit_event 原始链上事件
--    作用：保存扫描到的原始转账事件，用于重复处理、历史补偿与异常排查。
--          与 deposit_order 分离：事件是链上事实，订单是业务处理结果。
-- -----------------------------------------------------------------------------
CREATE TABLE deposit_event (
    id             BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '主键 ID',
    chain_code     VARCHAR(32)     NOT NULL                COMMENT '链编码',
    block_height   BIGINT          NOT NULL                COMMENT '所在区块高度',
    block_hash     VARCHAR(128)    NOT NULL                COMMENT '所在区块哈希，用于重组识别',
    tx_hash        VARCHAR(128)    NOT NULL                COMMENT '交易哈希/签名',
    event_index    INT             NOT NULL DEFAULT 0      COMMENT '事件下标：BTC 为 vout，EVM 为 logIndex，SOL 为指令内转账序号',
    event_type     VARCHAR(32)     NOT NULL                COMMENT '事件类型：NATIVE_TRANSFER/TOKEN_TRANSFER',
    from_address   VARCHAR(256)    NOT NULL                COMMENT '转出地址',
    to_address     VARCHAR(256)    NOT NULL                COMMENT '转入地址',
    asset_id       BIGINT UNSIGNED NOT NULL                COMMENT '资产 ID，关联 asset.id',
    amount         DECIMAL(38, 0)  NOT NULL                COMMENT '转账金额（原始单位）',
    contract_address VARCHAR(128)           DEFAULT NULL   COMMENT 'Token 合约地址；原生转账为 NULL',
    event_data     JSON                     DEFAULT NULL   COMMENT '原始事件载荷（含 vout/日志/指令明细），便于重放解析',
    event_status   VARCHAR(32)     NOT NULL DEFAULT 'DETECTED' COMMENT '状态：DETECTED 已发现/CONFIRMED 已确认/ORPHANED 已成孤块/PROCESSED 已处理',
    deposit_no     VARCHAR(64)              DEFAULT NULL   COMMENT '匹配到的充值订单号，未匹配为 NULL',
    created_at     DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '创建时间',
    updated_at     DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3) COMMENT '更新时间',
    PRIMARY KEY (id),
    UNIQUE KEY uk_event (chain_code, tx_hash, event_index, asset_id),
    KEY idx_to_address (to_address, chain_code),
    KEY idx_height_status (chain_code, block_height, event_status)
) ENGINE = InnoDB COMMENT = '原始链上转账事件';

-- -----------------------------------------------------------------------------
-- 3. deposit_order 充值订单
--    作用：充值业务的唯一处理实体，与 Ledger 入账在同一个数据库事务中提交。
--          幂等键 uk_deposit_event 是防止重复入账的第一道防线。
-- -----------------------------------------------------------------------------
CREATE TABLE deposit_order (
    id                    BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '主键 ID',
    deposit_no            VARCHAR(64)     NOT NULL                COMMENT '充值单号，业务唯一',
    user_id               BIGINT UNSIGNED NOT NULL                COMMENT '收款用户 ID',
    chain_code            VARCHAR(32)     NOT NULL                COMMENT '链编码',
    asset_id              BIGINT UNSIGNED NOT NULL                COMMENT '资产 ID',
    tx_hash               VARCHAR(128)    NOT NULL                COMMENT '交易哈希/签名',
    event_index           INT             NOT NULL DEFAULT 0      COMMENT '事件下标（vout/logIndex/指令序号）',
    from_address          VARCHAR(256)    NOT NULL                COMMENT '转出地址',
    to_address            VARCHAR(256)    NOT NULL                COMMENT '充值地址',
    amount                DECIMAL(38, 0)  NOT NULL                COMMENT '充值金额（原始单位）',
    block_height          BIGINT          NOT NULL                COMMENT '所在区块高度',
    block_hash            VARCHAR(128)    NOT NULL                COMMENT '所在区块哈希，重组时比对',
    confirmations         INT             NOT NULL DEFAULT 0      COMMENT '当前确认数',
    required_confirmations INT            NOT NULL                COMMENT '入账所需确认数（按链/资产配置快照）',
    risk_status           VARCHAR(32)     NOT NULL DEFAULT 'PASS' COMMENT '风控结论：PASS/REVIEW/REJECT',
    deposit_status        VARCHAR(32)     NOT NULL                COMMENT '状态：DETECTED/CONFIRMING/CONFIRMED/CREDITED/ORPHANED/REJECTED',
    ledger_tx_no          VARCHAR(64)              DEFAULT NULL   COMMENT '入账账本事务编号，用于三层核对',
    credited_at           DATETIME(3)              DEFAULT NULL   COMMENT '入账时间',
    version               BIGINT          NOT NULL DEFAULT 0      COMMENT '乐观锁版本，状态变更必须条件更新',
    created_at            DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '创建时间',
    updated_at            DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3) COMMENT '更新时间',
    PRIMARY KEY (id),
    UNIQUE KEY uk_deposit_no (deposit_no),
    UNIQUE KEY uk_deposit_event (chain_code, tx_hash, event_index, asset_id),
    KEY idx_user_asset (user_id, asset_id),
    KEY idx_status (deposit_status, chain_code),
    KEY idx_credited (credited_at)
) ENGINE = InnoDB COMMENT = '充值订单（幂等：链+交易+事件+资产）';

-- -----------------------------------------------------------------------------
-- 4. chain_transaction 链上交易
--    作用：一次业务提币/归集可能对应多笔链上交易（Gas 替换、RBF、重试），
--          通过 intent_id 关联交易意图，实现 1:N。
-- -----------------------------------------------------------------------------
CREATE TABLE chain_transaction (
    id                 BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '主键 ID',
    chain_tx_id        VARCHAR(64)     NOT NULL                COMMENT '链上交易记录编号，业务唯一',
    intent_id          VARCHAR(64)     NOT NULL                COMMENT '交易意图编号，关联 transaction_intent.intent_id',
    wallet_id          BIGINT UNSIGNED NOT NULL                COMMENT '出金钱包 ID',
    chain_code         VARCHAR(32)     NOT NULL                COMMENT '链编码',
    tx_hash            VARCHAR(128)             DEFAULT NULL   COMMENT '交易哈希；未签名前为 NULL',
    nonce              VARCHAR(78)              DEFAULT NULL   COMMENT 'ETH Nonce / BTC 无 / SOL 可用 slot 提示',
    block_height       BIGINT                   DEFAULT NULL   COMMENT '上链区块高度',
    block_hash         VARCHAR(128)             DEFAULT NULL   COMMENT '上链区块哈希',
    transaction_status VARCHAR(32)     NOT NULL                COMMENT '状态：UNSIGNED/SIGNED/BROADCASTING/PENDING/CONFIRMED/FINALIZED/REPLACED/DROPPED/FAILED',
    fee_amount         DECIMAL(38, 0)           DEFAULT NULL   COMMENT '实际手续费（原始单位）',
    raw_tx_encrypted   MEDIUMBLOB               DEFAULT NULL   COMMENT '加密后的原始/已签名交易字节，独立密钥加密，禁止明文私钥',
    broadcast_at       DATETIME(3)              DEFAULT NULL   COMMENT '首次广播时间',
    confirmed_at       DATETIME(3)              DEFAULT NULL   COMMENT '确认时间',
    created_at         DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '创建时间',
    updated_at         DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3) COMMENT '更新时间',
    PRIMARY KEY (id),
    UNIQUE KEY uk_chain_tx_id (chain_tx_id),
    UNIQUE KEY uk_chain_tx_hash (chain_code, tx_hash),
    KEY idx_intent (intent_id),
    KEY idx_wallet_status (wallet_id, transaction_status),
    KEY idx_nonce (wallet_id, chain_code, nonce)
) ENGINE = InnoDB COMMENT = '链上交易（与业务订单 1:N）';

-- -----------------------------------------------------------------------------
-- 5. transaction_broadcast_attempt 广播尝试
--    作用：区分“节点接收成功 / 广播超时 / 被拒绝 / 其他节点发现”，
--          广播超时不等于交易失败，必须按哈希/Nonce 反查后再决定。
-- -----------------------------------------------------------------------------
CREATE TABLE transaction_broadcast_attempt (
    id                BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '主键 ID',
    chain_tx_id       VARCHAR(64)     NOT NULL                COMMENT '链上交易记录编号',
    node_id           VARCHAR(128)    NOT NULL                COMMENT '广播节点标识（自建/第三方冗余节点）',
    attempt_no        INT             NOT NULL                COMMENT '同一节点上的第几次尝试',
    broadcast_status  VARCHAR(32)     NOT NULL                COMMENT '结果：ACCEPTED/TIMEOUT/REJECTED/ERROR',
    response_code     VARCHAR(64)              DEFAULT NULL   COMMENT '节点返回码',
    response_message  VARCHAR(512)             DEFAULT NULL   COMMENT '节点返回信息',
    broadcast_at      DATETIME(3)              DEFAULT NULL   COMMENT '广播时间',
    created_at        DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '创建时间',
    PRIMARY KEY (id),
    UNIQUE KEY uk_tx_node_attempt (chain_tx_id, node_id, attempt_no),
    KEY idx_status (broadcast_status, created_at)
) ENGINE = InnoDB COMMENT = '交易广播尝试记录';

-- -----------------------------------------------------------------------------
-- 6. wallet_utxo BTC UTXO 台账
--    作用：UTXO 选取与锁定必须是数据库内的原子条件更新（CAS），
--          否则两个归集任务可能同时花费同一个 UTXO。
-- -----------------------------------------------------------------------------
CREATE TABLE wallet_utxo (
    id           BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '主键 ID',
    wallet_id    BIGINT UNSIGNED NOT NULL                COMMENT '所属钱包 ID',
    chain_code   VARCHAR(32)     NOT NULL DEFAULT 'BTC'  COMMENT '链编码，固定 BTC',
    txid         VARCHAR(128)    NOT NULL                COMMENT '产生该 UTXO 的交易哈希',
    vout         INT             NOT NULL                COMMENT '输出索引',
    address      VARCHAR(256)    NOT NULL                COMMENT 'UTXO 所属地址',
    amount       DECIMAL(38, 0)  NOT NULL                COMMENT '金额（satoshi）',
    block_height BIGINT          NOT NULL                COMMENT '产生区块高度',
    utxo_status  VARCHAR(32)     NOT NULL                COMMENT '状态：AVAILABLE/LOCKED/PENDING_SPEND/SPENT/INVALIDATED',
    locked_by    VARCHAR(64)              DEFAULT NULL   COMMENT '锁定方（归集/提币任务号），用于排查与超时释放',
    lock_version BIGINT          NOT NULL DEFAULT 0      COMMENT 'CAS 版本号，每次状态变更递增',
    created_at   DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '创建时间',
    updated_at   DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3) COMMENT '更新时间',
    PRIMARY KEY (id),
    UNIQUE KEY uk_txid_vout (txid, vout),
    KEY idx_wallet_status (wallet_id, utxo_status),
    KEY idx_address (address)
) ENGINE = InnoDB COMMENT = 'BTC UTXO 台账（原子锁定）';

-- -----------------------------------------------------------------------------
-- 7. wallet_nonce ETH Nonce 分配
--    作用：钱包级 Nonce 强一致分配，唯一键防止重复占用；
--          Nonce 不能简单用 MAX(nonce)+1，需结合链上待处理交易与替换交易。
-- -----------------------------------------------------------------------------
CREATE TABLE wallet_nonce (
    id                BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '主键 ID',
    wallet_id         BIGINT UNSIGNED NOT NULL                COMMENT '钱包 ID',
    chain_code        VARCHAR(32)     NOT NULL                COMMENT '链编码，固定 ETH',
    nonce             VARCHAR(78)     NOT NULL                COMMENT 'Nonce 值（字符串存储，兼容大整数）',
    business_order_id VARCHAR(64)              DEFAULT NULL   COMMENT '占用该 Nonce 的业务订单号',
    nonce_status      VARCHAR(32)     NOT NULL                COMMENT '状态：RESERVED/SIGNED/BROADCASTED/CONFIRMED/REPLACED/RELEASED',
    reserved_at       DATETIME(3)              DEFAULT NULL   COMMENT '占用时间',
    updated_at        DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3) COMMENT '更新时间',
    created_at        DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '创建时间',
    PRIMARY KEY (id),
    UNIQUE KEY uk_wallet_nonce (wallet_id, chain_code, nonce),
    KEY idx_order (business_order_id)
) ENGINE = InnoDB COMMENT = 'ETH Nonce 分配（唯一占用）';

-- -----------------------------------------------------------------------------
-- 8. wallet_blockhash SOL Blockhash
--    作用：记录 Blockhash 与最后有效高度，避免用过期 Blockhash 重复签名广播。
-- -----------------------------------------------------------------------------
CREATE TABLE wallet_blockhash (
    id                     BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '主键 ID',
    wallet_id              BIGINT UNSIGNED NOT NULL                COMMENT '钱包 ID',
    chain_code             VARCHAR(32)     NOT NULL DEFAULT 'SOL'  COMMENT '链编码，固定 SOL',
    blockhash              VARCHAR(128)    NOT NULL                COMMENT '最近区块 Blockhash',
    last_valid_block_height BIGINT         NOT NULL                COMMENT '该 Blockhash 最后有效高度',
    blockhash_status       VARCHAR(32)     NOT NULL                COMMENT '状态：FRESH/USED/EXPIRED',
    created_at             DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '创建时间',
    PRIMARY KEY (id),
    UNIQUE KEY uk_wallet_blockhash (wallet_id, blockhash),
    KEY idx_wallet_status (wallet_id, blockhash_status)
) ENGINE = InnoDB COMMENT = 'SOL Blockhash 有效期管理';