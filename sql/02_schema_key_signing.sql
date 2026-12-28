-- =============================================================================
-- CEX 自托管钱包 / 机构级数字资产托管平台
-- 02 密钥域（Key Domain）+ 签名域（Signing Domain）
--
-- 安全约束（必须在生产环境强制）：
--   1. 本库只存密钥“元数据、公钥、HSM 对象引用”，绝不存私钥/MPC 分片明文。
--   2. 签名请求可执行化之前必须存在绑定交易摘要的一次性授权（signing_authorization）。
--   3. 审批摘要与签名摘要必须一致，任何字段变化都要重新走授权流程。
-- =============================================================================

SET NAMES utf8mb4;
USE cex_custody;

DROP TABLE IF EXISTS sign_audit_log;
DROP TABLE IF EXISTS mpc_sign_participant_record;
DROP TABLE IF EXISTS mpc_sign_session;
DROP TABLE IF EXISTS sign_request;
DROP TABLE IF EXISTS signing_authorization;
DROP TABLE IF EXISTS transaction_approval_record;
DROP TABLE IF EXISTS transaction_approval;
DROP TABLE IF EXISTS transaction_intent;
DROP TABLE IF EXISTS signing_policy;
DROP TABLE IF EXISTS key_usage_audit;
DROP TABLE IF EXISTS key_ceremony;
DROP TABLE IF EXISTS key_participant;
DROP TABLE IF EXISTS key_set;

-- -----------------------------------------------------------------------------
-- 1. key_set 密钥集
--    作用：一个钱包对应的密码学密钥集元数据（曲线、门限、算法、公钥）。
--          BTC/ETH 使用 secp256k1 + ECDSA；SOL 使用 Ed25519 + EdDSA。
-- -----------------------------------------------------------------------------
CREATE TABLE key_set (
    id                BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '主键 ID',
    key_set_code      VARCHAR(64)     NOT NULL                COMMENT '密钥集编码：KS-BTC-HOT-001',
    chain_code        VARCHAR(32)     NOT NULL                COMMENT '所属链编码',
    algorithm         VARCHAR(32)     NOT NULL                COMMENT '签名算法：ECDSA/EDDSA/SCHNORR',
    curve_name        VARCHAR(32)     NOT NULL                COMMENT '曲线：SECP256K1/ED25519',
    key_type          VARCHAR(32)     NOT NULL                COMMENT '密钥托管形态：MPC/HSM/OFFLINE',
    derivation_scheme VARCHAR(32)     NOT NULL DEFAULT 'BIP32' COMMENT '派生体系：BIP32（BTC/ETH）/SLIP0010（SOL）/NONE 不可派生',
    threshold_m       INT             NOT NULL                COMMENT 'MPC 门限 m：完成签名所需参与方数量',
    participant_n     INT             NOT NULL                COMMENT 'MPC 参与方总数 n',
    public_key        VARCHAR(512)             DEFAULT NULL   COMMENT '聚合公钥（十六进制），用于独立验签',
    key_version       INT             NOT NULL DEFAULT 1      COMMENT '密钥版本，轮换时递增；历史版本需保留以控制旧地址',
    key_status        VARCHAR(32)     NOT NULL                COMMENT '状态：GENERATED/ACTIVE/SUSPENDED/COMPROMISED/RETIRED/DESTROYED',
    created_at        DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '创建时间',
    updated_at        DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3) COMMENT '更新时间',
    PRIMARY KEY (id),
    UNIQUE KEY uk_key_set_code (key_set_code, key_version),
    KEY idx_chain_status (chain_code, key_status)
) ENGINE = InnoDB COMMENT = '密钥集元数据（不含私钥与分片）';

-- -----------------------------------------------------------------------------
-- 2. key_participant MPC 参与方
--    作用：记录 MPC 参与方的独立安全域、HSM 与分片存放位置引用。
--          分片本身由参与方独立保管，数据库只保存 HSM 对象引用。
-- -----------------------------------------------------------------------------
CREATE TABLE key_participant (
    id                BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '主键 ID',
    key_set_id        BIGINT UNSIGNED NOT NULL                COMMENT '密钥集 ID，关联 key_set.id',
    participant_code  VARCHAR(64)     NOT NULL                COMMENT '参与方编码：KS-BTC-HOT-001-P1',
    security_domain   VARCHAR(128)    NOT NULL                COMMENT '独立安全域标识，参与方之间不得共用管理面',
    region_code       VARCHAR(32)     NOT NULL                COMMENT '部署区域，参与方应跨区域分布',
    hsm_cluster_id    VARCHAR(128)             DEFAULT NULL   COMMENT 'HSM 集群标识',
    hsm_key_reference VARCHAR(256)             DEFAULT NULL   COMMENT 'HSM 内部对象引用（不是密钥材料本身）',
    participant_status VARCHAR(32)    NOT NULL                COMMENT '状态：READY/SUSPENDED/REVOKED',
    created_at        DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '创建时间',
    updated_at        DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3) COMMENT '更新时间',
    PRIMARY KEY (id),
    UNIQUE KEY uk_key_participant (key_set_id, participant_code)
) ENGINE = InnoDB COMMENT = 'MPC 参与方与 HSM 引用';

-- -----------------------------------------------------------------------------
-- 3. key_ceremony 密钥仪式
--    作用：DKG 生成、分片刷新、轮换、恢复的过程元数据与审计引用。
--          不保存协议中间值、随机数、预计算材料。
-- -----------------------------------------------------------------------------
CREATE TABLE key_ceremony (
    id                BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '主键 ID',
    ceremony_id       VARCHAR(64)     NOT NULL                COMMENT '仪式编号，全局唯一',
    key_set_id        BIGINT UNSIGNED NOT NULL                COMMENT '目标密钥集 ID',
    ceremony_type     VARCHAR(32)     NOT NULL                COMMENT '类型：DKG 生成/REFRESH 刷新/ROTATION 轮换/RECOVERY 恢复',
    participant_count INT             NOT NULL                COMMENT '参与方数量',
    threshold_m       INT             NOT NULL                COMMENT '本次仪式门限',
    ceremony_status   VARCHAR(32)     NOT NULL                COMMENT '状态：PENDING/RUNNING/SUCCESS/FAILED/ABORTED',
    initiated_by      VARCHAR(64)              DEFAULT NULL   COMMENT '发起人',
    approved_by       VARCHAR(512)             DEFAULT NULL   COMMENT '审批人列表（逗号分隔），用于多人授权留痕',
    started_at        DATETIME(3)              DEFAULT NULL   COMMENT '开始时间',
    completed_at      DATETIME(3)              DEFAULT NULL   COMMENT '完成时间',
    created_at        DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '创建时间',
    PRIMARY KEY (id),
    UNIQUE KEY uk_ceremony_id (ceremony_id),
    KEY idx_key_set (key_set_id, ceremony_type)
) ENGINE = InnoDB COMMENT = '密钥仪式（DKG/刷新/轮换/恢复）元数据';

-- -----------------------------------------------------------------------------
-- 4. key_usage_audit 密钥使用审计
--    作用：记录密钥材料的每一次使用、导入、导出拒绝等操作，进入防篡改审计。
-- -----------------------------------------------------------------------------
CREATE TABLE key_usage_audit (
    id          BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '主键 ID',
    key_set_id  BIGINT UNSIGNED NOT NULL                COMMENT '密钥集 ID',
    usage_type  VARCHAR(32)     NOT NULL                COMMENT '使用类型：SIGN/KEY_GEN/REFRESH/EXPORT_DENIED/RECOVER',
    operator_id VARCHAR(64)     NOT NULL                COMMENT '操作人或服务身份',
    request_ref VARCHAR(64)              DEFAULT NULL   COMMENT '关联签名请求/仪式编号',
    result_code VARCHAR(32)     NOT NULL                COMMENT '结果码：OK/DENIED/FAILED',
    detail      VARCHAR(1024)            DEFAULT NULL   COMMENT '审计详情（禁止写入密钥材料与分片）',
    created_at  DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '创建时间',
    PRIMARY KEY (id),
    KEY idx_key_set_time (key_set_id, created_at)
) ENGINE = InnoDB COMMENT = '密钥使用审计';

-- -----------------------------------------------------------------------------
-- 5. signing_policy 签名策略（四层安全策略的承载）
--    作用：按 钱包安全域 × 链 × 业务类型 定义单笔/小时/日限额与审批要求。
--          金额为原始单位；policy_version 用于锁定审批时的策略快照。
-- -----------------------------------------------------------------------------
CREATE TABLE signing_policy (
    id                 BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '主键 ID',
    policy_code        VARCHAR(64)     NOT NULL                COMMENT '策略编码：POL-HOT-WITHDRAWAL',
    wallet_domain_id   BIGINT UNSIGNED NOT NULL                COMMENT '适用钱包安全域 ID，关联 wallet_domain.id',
    chain_code         VARCHAR(32)     NOT NULL                COMMENT '适用链编码',
    business_type      VARCHAR(32)     NOT NULL                COMMENT '业务类型：WITHDRAWAL/CONSOLIDATION/REFILL/COLD_TRANSFER/GAS_FUNDING',
    single_tx_limit    DECIMAL(38, 0)           DEFAULT NULL   COMMENT '单笔限额（原始单位）；NULL 表示不限制',
    hourly_limit       DECIMAL(38, 0)           DEFAULT NULL   COMMENT '小时累计限额（原始单位）',
    daily_limit        DECIMAL(38, 0)           DEFAULT NULL   COMMENT '日累计限额（原始单位）',
    require_approval   TINYINT(1)      NOT NULL DEFAULT 0      COMMENT '是否需要人工审批：1 需要 / 0 自动审批',
    approval_threshold INT             NOT NULL DEFAULT 0      COMMENT '所需审批人数（业务审批，不等同 MPC 门限）',
    policy_version     INT             NOT NULL DEFAULT 1      COMMENT '策略版本号，审批与签名必须绑定同一版本',
    policy_status      VARCHAR(32)     NOT NULL DEFAULT 'ACTIVE' COMMENT '状态：DRAFT/ACTIVE/RETIRED',
    effective_at       DATETIME(3)              DEFAULT NULL   COMMENT '生效时间',
    created_at         DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '创建时间',
    updated_at         DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3) COMMENT '更新时间',
    PRIMARY KEY (id),
    UNIQUE KEY uk_policy_version (policy_code, policy_version),
    KEY idx_domain_biz (wallet_domain_id, business_type)
) ENGINE = InnoDB COMMENT = '签名策略与限额';

-- -----------------------------------------------------------------------------
-- 6. transaction_intent 交易意图
--    作用：业务系统提交的“要做什么”，是签名链路唯一入口。
--          签名平台必须基于原始交易字节独立解析并重算 transaction_digest。
-- -----------------------------------------------------------------------------
CREATE TABLE transaction_intent (
    id                BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '主键 ID',
    intent_id         VARCHAR(64)     NOT NULL                COMMENT '交易意图编号，全局唯一',
    business_type     VARCHAR(32)     NOT NULL                COMMENT '业务类型：WITHDRAWAL/CONSOLIDATION/REFILL/COLD_TRANSFER/GAS_FUNDING',
    business_order_id VARCHAR(64)     NOT NULL                COMMENT '业务订单号，用于与提币/归集订单双向追溯',
    wallet_id         BIGINT UNSIGNED NOT NULL                COMMENT '出金钱包 ID，关联 wallet.id',
    chain_code        VARCHAR(32)     NOT NULL                COMMENT '链编码',
    asset_id          BIGINT UNSIGNED NOT NULL                COMMENT '资产 ID，关联 asset.id',
    from_address      VARCHAR(256)    NOT NULL                COMMENT '出金地址（必须属于该钱包）',
    to_address        VARCHAR(256)    NOT NULL                COMMENT '收款地址（提币为用户地址 / 归集为平台地址）',
    amount            DECIMAL(38, 0)  NOT NULL                COMMENT '转账金额（原始单位）',
    max_fee           DECIMAL(38, 0)           DEFAULT NULL   COMMENT '手续费上限（原始单位）',
    transaction_type  VARCHAR(32)     NOT NULL                COMMENT '交易类型：NATIVE_TRANSFER/TOKEN_TRANSFER/CONTRACT_CALL/PSBT',
    contract_address  VARCHAR(128)             DEFAULT NULL   COMMENT 'Token 合约地址；原生转账为 NULL',
    transaction_digest VARCHAR(128)            DEFAULT NULL   COMMENT '签名平台独立解析后计算的规范化交易摘要',
    policy_version    INT                      DEFAULT NULL   COMMENT '评估时使用的策略版本',
    intent_status     VARCHAR(32)     NOT NULL                COMMENT '状态：CREATED/DECODED/POLICY_REJECTED/APPROVED/SIGNING/SIGNED/FAILED',
    created_at        DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '创建时间',
    updated_at        DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3) COMMENT '更新时间',
    PRIMARY KEY (id),
    UNIQUE KEY uk_intent_id (intent_id),
    KEY idx_business_order (business_type, business_order_id),
    KEY idx_wallet_time (wallet_id, created_at)
) ENGINE = InnoDB COMMENT = '交易意图（签名链路入口）';

-- -----------------------------------------------------------------------------
-- 7. transaction_approval 交易审批单
--    作用：多人审批聚合。审批对象是交易摘要，而不是订单描述。
-- -----------------------------------------------------------------------------
CREATE TABLE transaction_approval (
    id                BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '主键 ID',
    approval_id       VARCHAR(64)     NOT NULL                COMMENT '审批单编号，全局唯一',
    intent_id         VARCHAR(64)     NOT NULL                COMMENT '交易意图编号',
    business_order_id VARCHAR(64)     NOT NULL                COMMENT '业务订单号',
    transaction_digest VARCHAR(128)   NOT NULL                COMMENT '被审批的交易摘要（必须与签名摘要一致）',
    policy_id         BIGINT UNSIGNED NOT NULL                COMMENT '适用的签名策略 ID',
    approval_status   VARCHAR(32)     NOT NULL                COMMENT '状态：PENDING/APPROVED/REJECTED/EXPIRED',
    required_approvers INT            NOT NULL                COMMENT '所需审批人数',
    approved_count    INT             NOT NULL DEFAULT 0      COMMENT '已批准人数',
    expires_at        DATETIME(3)     NOT NULL                COMMENT '审批有效期，过期必须重新审批',
    created_at        DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '创建时间',
    updated_at        DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3) COMMENT '更新时间',
    PRIMARY KEY (id),
    UNIQUE KEY uk_approval_id (approval_id),
    KEY idx_intent (intent_id),
    KEY idx_business_order (business_order_id)
) ENGINE = InnoDB COMMENT = '交易审批单';

-- -----------------------------------------------------------------------------
-- 8. transaction_approval_record 审批动作明细
--    作用：记录每个审批人的独立动作与所批准的摘要，满足职责分离与不可抵赖。
-- -----------------------------------------------------------------------------
CREATE TABLE transaction_approval_record (
    id               BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '主键 ID',
    approval_id      VARCHAR(64)     NOT NULL                COMMENT '审批单编号',
    approver_id      VARCHAR(64)     NOT NULL                COMMENT '审批人 ID，禁止与发起人/策略管理员冲突',
    approval_action  VARCHAR(32)     NOT NULL                COMMENT '动作：APPROVE/REJECT',
    approved_digest  VARCHAR(128)    NOT NULL                COMMENT '审批人确认的交易摘要',
    comment          VARCHAR(512)             DEFAULT NULL   COMMENT '审批意见',
    created_at       DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '创建时间',
    PRIMARY KEY (id),
    UNIQUE KEY uk_approval_operator (approval_id, approver_id)
) ENGINE = InnoDB COMMENT = '审批动作明细';

-- -----------------------------------------------------------------------------
-- 9. signing_authorization 一次性签名授权
--    作用：把“审批结果”兑换为“可执行的密码学授权”，绑定摘要/钱包/策略版本/有效期，
--          一次性使用，防止重放与审批-签名不一致。
-- -----------------------------------------------------------------------------
CREATE TABLE signing_authorization (
    id                BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '主键 ID',
    authorization_id  VARCHAR(64)     NOT NULL                COMMENT '授权编号，全局唯一',
    intent_id         VARCHAR(64)     NOT NULL                COMMENT '交易意图编号',
    wallet_id         BIGINT UNSIGNED NOT NULL                COMMENT '出金钱包 ID',
    transaction_digest VARCHAR(128)   NOT NULL                COMMENT '绑定的交易摘要',
    policy_version    INT             NOT NULL                COMMENT '绑定的策略版本',
    approval_id       VARCHAR(64)              DEFAULT NULL   COMMENT '来源审批单（自动审批可为空）',
    authorization_status VARCHAR(32)  NOT NULL                COMMENT '状态：ISSUED/USED/EXPIRED/REVOKED',
    expires_at        DATETIME(3)     NOT NULL                COMMENT '授权过期时间，超过必须重新授权',
    used_at           DATETIME(3)              DEFAULT NULL   COMMENT '被使用的时间（一次性）',
    created_at        DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '创建时间',
    updated_at        DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3) COMMENT '更新时间',
    PRIMARY KEY (id),
    UNIQUE KEY uk_authorization_id (authorization_id),
    KEY idx_intent (intent_id),
    KEY idx_status_expire (authorization_status, expires_at)
) ENGINE = InnoDB COMMENT = '一次性签名授权';

-- -----------------------------------------------------------------------------
-- 10. sign_request 签名请求
--     作用：签名网关的持久化实体，幂等键为 request_id，每个意图仅一条。
-- -----------------------------------------------------------------------------
CREATE TABLE sign_request (
    id                BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '主键 ID',
    request_id        VARCHAR(64)     NOT NULL                COMMENT '签名请求编号，全局唯一，幂等键',
    intent_id         VARCHAR(64)     NOT NULL                COMMENT '交易意图编号，一个意图只允许一条签名请求',
    business_type     VARCHAR(32)     NOT NULL                COMMENT '业务类型',
    business_order_id VARCHAR(64)     NOT NULL                COMMENT '业务订单号',
    wallet_id         BIGINT UNSIGNED NOT NULL                COMMENT '出金钱包 ID',
    key_set_id        BIGINT UNSIGNED NOT NULL                COMMENT '使用密钥集 ID',
    chain_code        VARCHAR(32)     NOT NULL                COMMENT '链编码',
    transaction_digest VARCHAR(128)   NOT NULL                COMMENT '请求签名摘要（必须等于授权绑定摘要）',
    authorization_id  VARCHAR(64)              DEFAULT NULL   COMMENT '使用的一次性授权编号',
    approval_id       VARCHAR(64)              DEFAULT NULL   COMMENT '来源审批单',
    policy_version    INT             NOT NULL                COMMENT '策略版本',
    sign_status       VARCHAR(32)     NOT NULL                COMMENT '状态：RECEIVED/POLICY_CHECKING/WAITING_APPROVAL/AUTHORIZED/SIGNING/SIGNED/FAILED/EXPIRED',
    expires_at        DATETIME(3)     NOT NULL                COMMENT '请求过期时间',
    signed_at         DATETIME(3)              DEFAULT NULL   COMMENT '签名完成时间',
    created_at        DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '创建时间',
    updated_at        DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3) COMMENT '更新时间',
    PRIMARY KEY (id),
    UNIQUE KEY uk_request_id (request_id),
    UNIQUE KEY uk_intent_id (intent_id),
    KEY idx_business_order (business_order_id),
    KEY idx_wallet_status (wallet_id, sign_status)
) ENGINE = InnoDB COMMENT = '签名请求';

-- -----------------------------------------------------------------------------
-- 11. mpc_sign_session MPC 签名会话
--     作用：一次联合签名的协议会话元数据与结果。
-- -----------------------------------------------------------------------------
CREATE TABLE mpc_sign_session (
    id                BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '主键 ID',
    session_id        VARCHAR(64)     NOT NULL                COMMENT 'MPC 会话编号，全局唯一',
    request_id        VARCHAR(64)     NOT NULL                COMMENT '关联签名请求编号',
    key_set_id        BIGINT UNSIGNED NOT NULL                COMMENT '密钥集 ID',
    protocol_version  VARCHAR(64)     NOT NULL                COMMENT 'MPC 协议版本，升级需双人复核',
    participant_count INT             NOT NULL                COMMENT '实际参与方数量',
    threshold_m       INT             NOT NULL                COMMENT '本次会话门限',
    session_status    VARCHAR(32)     NOT NULL                COMMENT '状态：CREATED/RUNNING/SUCCESS/FAILED/ABORTED',
    started_at        DATETIME(3)              DEFAULT NULL   COMMENT '开始时间',
    completed_at      DATETIME(3)              DEFAULT NULL   COMMENT '完成时间',
    failure_code      VARCHAR(64)              DEFAULT NULL   COMMENT '失败码',
    created_at        DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '创建时间',
    PRIMARY KEY (id),
    UNIQUE KEY uk_session_id (session_id),
    KEY idx_request_id (request_id)
) ENGINE = InnoDB COMMENT = 'MPC 联合签名会话';

-- -----------------------------------------------------------------------------
-- 12. mpc_sign_participant_record 参与方执行记录
--     作用：仅记录参与方执行状态、时间、HSM 操作引用。
--          严禁落库：私钥分片、临时随机数、ECDSA 预计算材料、协议敏感中间值。
-- -----------------------------------------------------------------------------
CREATE TABLE mpc_sign_participant_record (
    id                BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '主键 ID',
    session_id        VARCHAR(64)     NOT NULL                COMMENT 'MPC 会话编号',
    participant_code  VARCHAR(64)     NOT NULL                COMMENT '参与方编码',
    participant_status VARCHAR(32)    NOT NULL                COMMENT '状态：WAITING/PARTICIPATING/SUCCESS/FAILED',
    hsm_operation_id  VARCHAR(128)             DEFAULT NULL   COMMENT 'HSM 操作流水号，用于硬件侧审计对齐',
    started_at        DATETIME(3)              DEFAULT NULL   COMMENT '开始时间',
    completed_at      DATETIME(3)              DEFAULT NULL   COMMENT '完成时间',
    failure_code      VARCHAR(64)              DEFAULT NULL   COMMENT '失败码',
    created_at        DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '创建时间',
    PRIMARY KEY (id),
    UNIQUE KEY uk_session_participant (session_id, participant_code)
) ENGINE = InnoDB COMMENT = 'MPC 参与方执行记录（不含任何密钥材料）';

-- -----------------------------------------------------------------------------
-- 13. sign_audit_log 签名审计日志
--     作用：签名链路不可变审计，应同步进入独立防篡改审计系统。
-- -----------------------------------------------------------------------------
CREATE TABLE sign_audit_log (
    id               BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '主键 ID',
    sign_request_id  VARCHAR(64)     NOT NULL                COMMENT '签名请求编号',
    request_digest   VARCHAR(128)    NOT NULL                COMMENT '请求摘要',
    operator_id      VARCHAR(64)     NOT NULL                COMMENT '操作服务/人员身份',
    operation_type   VARCHAR(32)     NOT NULL                COMMENT '操作类型：DECODE/POLICY_CHECK/APPROVE/SIGN/BROADCAST/REJECT',
    operation_result VARCHAR(32)     NOT NULL                COMMENT '结果：OK/DENIED/FAILED',
    policy_result    VARCHAR(1024)            DEFAULT NULL   COMMENT '策略评估明细（规则命中情况）',
    created_at       DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '创建时间',
    PRIMARY KEY (id),
    KEY idx_request_time (sign_request_id, created_at)
) ENGINE = InnoDB COMMENT = '签名审计日志';