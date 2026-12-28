-- =============================================================================
-- CEX 自托管钱包 / 机构级数字资产托管平台
-- 04 归集域（Consolidation）+ 提币域（Withdrawal）+ 账本域（Ledger）
--
-- 账本设计要点：
--   1. 复式记账：同一 ledger_transaction 下 借方合计 = 贷方合计（CHECK 强约束）。
--   2. account_balance 为科目余额快照，必须等于该科目所有分录的净额（由验证脚本核对）。
--   3. 归集是平台钱包之间的资产迁移，绝不对用户余额二次入账。
-- =============================================================================

SET NAMES utf8mb4;
USE cex_custody;

DROP VIEW IF EXISTS v_account_balance;
DROP TABLE IF EXISTS ledger_entry;
DROP TABLE IF EXISTS ledger_transaction;
DROP TABLE IF EXISTS account_balance;
DROP TABLE IF EXISTS ledger_account;
DROP TABLE IF EXISTS withdrawal_risk_record;
DROP TABLE IF EXISTS withdrawal_quota_usage;
DROP TABLE IF EXISTS withdrawal_whitelist;
DROP TABLE IF EXISTS withdrawal_order;
DROP TABLE IF EXISTS consolidation_order;
DROP TABLE IF EXISTS consolidation_policy;

-- -----------------------------------------------------------------------------
-- 1. consolidation_policy 归集策略
--    作用：定义某链某资产的归集来源、目标钱包、最小金额与调度周期。
-- -----------------------------------------------------------------------------
CREATE TABLE consolidation_policy (
    id               BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '主键 ID',
    policy_code      VARCHAR(64)     NOT NULL                COMMENT '策略编码，全局唯一',
    chain_code       VARCHAR(32)     NOT NULL                COMMENT '链编码',
    asset_id         BIGINT UNSIGNED NOT NULL                COMMENT '资产 ID',
    source_wallet_type VARCHAR(32)   NOT NULL DEFAULT 'DEPOSIT' COMMENT '来源钱包类型：DEPOSIT 充值地址',
    target_wallet_id BIGINT UNSIGNED NOT NULL                COMMENT '归集目标钱包 ID（温钱包/热钱包）',
    min_amount       DECIMAL(38, 0)  NOT NULL                COMMENT '触发归集的最小余额（原始单位）',
    max_amount       DECIMAL(38, 0)           DEFAULT NULL   COMMENT '单笔归集上限，NULL 不限',
    fee_ratio_bp     INT             NOT NULL DEFAULT 0      COMMENT '手续费预算比例（万分比），用于费用可行性判断',
    require_gas_check TINYINT(1)     NOT NULL DEFAULT 0      COMMENT '是否要求先检查 Gas（ERC20/SPL Token 必须为 1）',
    schedule_cron    VARCHAR(64)              DEFAULT NULL   COMMENT '调度表达式，如 0 */10 * * * ?',
    policy_status    VARCHAR(32)     NOT NULL DEFAULT 'ACTIVE' COMMENT '状态：ACTIVE/PAUSED/RETIRED',
    created_at       DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '创建时间',
    updated_at       DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3) COMMENT '更新时间',
    PRIMARY KEY (id),
    UNIQUE KEY uk_policy_code (policy_code),
    KEY idx_chain_asset (chain_code, asset_id)
) ENGINE = InnoDB COMMENT = '归集策略';

-- -----------------------------------------------------------------------------
-- 2. consolidation_order 归集订单
--    作用：充值地址 → 平台钱包的资金迁移任务，含 Gas Funding 子类型。
--          order_type=GAS_FUNDING 时先补 Gas，再执行 Token 归集。
-- -----------------------------------------------------------------------------
CREATE TABLE consolidation_order (
    id                 BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '主键 ID',
    consolidation_no   VARCHAR(64)     NOT NULL                COMMENT '归集单号，业务唯一',
    chain_code         VARCHAR(32)     NOT NULL                COMMENT '链编码',
    asset_id           BIGINT UNSIGNED NOT NULL                COMMENT '资产 ID',
    order_type         VARCHAR(32)     NOT NULL DEFAULT 'CONSOLIDATION' COMMENT '类型：CONSOLIDATION 资产归集 / GAS_FUNDING 补充 Gas',
    source_wallet_id   BIGINT UNSIGNED NOT NULL                COMMENT '来源钱包 ID（充值钱包）',
    source_address     VARCHAR(256)    NOT NULL                COMMENT '来源地址',
    target_wallet_id   BIGINT UNSIGNED NOT NULL                COMMENT '目标钱包 ID（温钱包/热钱包）',
    target_address     VARCHAR(256)    NOT NULL                COMMENT '目标地址',
    amount             DECIMAL(38, 0)  NOT NULL                COMMENT '归集金额（原始单位）',
    fee_amount         DECIMAL(38, 0)  NOT NULL DEFAULT 0      COMMENT '预计手续费（原始单位）',
    gas_fund_amount    DECIMAL(38, 0)  NOT NULL DEFAULT 0      COMMENT '已补充的 Gas 金额（原始单位）',
    tx_hash            VARCHAR(128)             DEFAULT NULL   COMMENT '链上交易哈希',
    consolidation_status VARCHAR(32)   NOT NULL                COMMENT '状态：CREATED/CHECKING_BALANCE/CHECKING_FEE/WAITING_GAS/READY_TO_SIGN/SIGNING/BROADCASTING/PENDING_CONFIRMATION/SUCCESS/FAILED/REJECTED/EXPIRED/NEEDS_RECONCILIATION',
    retry_count        INT             NOT NULL DEFAULT 0      COMMENT '重试次数',
    next_action_at     DATETIME(3)              DEFAULT NULL   COMMENT '下次调度时间，支撑退避重试',
    fail_reason        VARCHAR(512)             DEFAULT NULL   COMMENT '失败原因',
    created_at         DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '创建时间',
    updated_at         DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3) COMMENT '更新时间',
    PRIMARY KEY (id),
    UNIQUE KEY uk_consolidation_no (consolidation_no),
    KEY idx_status_next (consolidation_status, next_action_at),
    KEY idx_source (source_wallet_id, source_address),
    KEY idx_tx_hash (chain_code, tx_hash)
) ENGINE = InnoDB COMMENT = '归集订单（含 Gas Funding）';

-- -----------------------------------------------------------------------------
-- 3. withdrawal_order 提币订单
--    作用：提币业务状态机（与链上交易状态解耦）。
--          withdrawal_no 与 client_request_id 双幂等键。
-- -----------------------------------------------------------------------------
CREATE TABLE withdrawal_order (
    id                 BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '主键 ID',
    withdrawal_no      VARCHAR(64)     NOT NULL                COMMENT '提币单号，业务唯一',
    client_request_id  VARCHAR(64)              DEFAULT NULL   COMMENT '客户端请求 ID，接口级幂等键',
    user_id            BIGINT UNSIGNED NOT NULL                COMMENT '用户 ID',
    chain_code         VARCHAR(32)     NOT NULL                COMMENT '链编码',
    asset_id           BIGINT UNSIGNED NOT NULL                COMMENT '资产 ID',
    from_wallet_id     BIGINT UNSIGNED          DEFAULT NULL   COMMENT '出金热钱包 ID，风控通过后分配',
    to_address         VARCHAR(256)    NOT NULL                COMMENT '提币目标地址',
    to_address_tag     VARCHAR(128)             DEFAULT NULL   COMMENT '目标地址 Tag/Memo（部分链必需）',
    amount             DECIMAL(38, 0)  NOT NULL                COMMENT '提币到账金额（原始单位）',
    fee_amount         DECIMAL(38, 0)  NOT NULL                COMMENT '平台收取手续费（原始单位）',
    total_amount       DECIMAL(38, 0)  NOT NULL                COMMENT '用户总扣款 = amount + fee_amount',
    risk_level         VARCHAR(32)     NOT NULL DEFAULT 'LOW'  COMMENT '风险等级：LOW/MEDIUM/HIGH/CRITICAL',
    risk_status        VARCHAR(32)     NOT NULL DEFAULT 'PENDING' COMMENT '风控状态：PENDING/PASS/REVIEW/REJECT',
    approval_status    VARCHAR(32)     NOT NULL DEFAULT 'NOT_REQUIRED' COMMENT '审批状态：NOT_REQUIRED/PENDING/APPROVED/REJECTED',
    withdrawal_status  VARCHAR(32)     NOT NULL                COMMENT '状态：CREATED/RISK_CHECKING/FROZEN/APPROVING/APPROVED/PROCESSING/COMPLETED/REJECTED/FAILED/CANCELED',
    ledger_tx_no       VARCHAR(64)              DEFAULT NULL   COMMENT '结算账本事务编号',
    version            BIGINT          NOT NULL DEFAULT 0      COMMENT '乐观锁版本，状态跃迁必须条件更新',
    created_at         DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '创建时间',
    updated_at         DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3) COMMENT '更新时间',
    PRIMARY KEY (id),
    UNIQUE KEY uk_withdrawal_no (withdrawal_no),
    UNIQUE KEY uk_client_request (client_request_id),
    KEY idx_user_status (user_id, withdrawal_status),
    KEY idx_status (withdrawal_status, chain_code)
) ENGINE = InnoDB COMMENT = '提币订单';

-- -----------------------------------------------------------------------------
-- 4. withdrawal_whitelist 提币白名单
--    作用：地址白名单 + 冷静期，修改白名单需强认证并延迟生效。
-- -----------------------------------------------------------------------------
CREATE TABLE withdrawal_whitelist (
    id           BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '主键 ID',
    user_id      BIGINT UNSIGNED NOT NULL                COMMENT '用户 ID',
    chain_code   VARCHAR(32)     NOT NULL                COMMENT '链编码',
    address      VARCHAR(256)    NOT NULL                COMMENT '白名单地址',
    address_tag  VARCHAR(128)             DEFAULT NULL   COMMENT '地址 Tag/Memo',
    wl_status    VARCHAR(32)     NOT NULL                COMMENT '状态：PENDING_COOLING 冷静期/ACTIVE 生效/DISABLED 停用',
    effective_at DATETIME(3)     NOT NULL                COMMENT '生效时间（冷静期结束）',
    created_at   DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '创建时间',
    updated_at   DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3) COMMENT '更新时间',
    PRIMARY KEY (id),
    UNIQUE KEY uk_user_chain_address (user_id, chain_code, address),
    KEY idx_status_effective (wl_status, effective_at)
) ENGINE = InnoDB COMMENT = '提币地址白名单';

-- -----------------------------------------------------------------------------
-- 5. withdrawal_quota_usage 提币额度占用
--    作用：钱包级小时/日累计额度统计，签名前由策略引擎校验。
-- -----------------------------------------------------------------------------
CREATE TABLE withdrawal_quota_usage (
    id           BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '主键 ID',
    wallet_id    BIGINT UNSIGNED NOT NULL                COMMENT '钱包 ID',
    chain_code   VARCHAR(32)     NOT NULL                COMMENT '链编码',
    asset_id     BIGINT UNSIGNED NOT NULL                COMMENT '资产 ID',
    quota_scope  VARCHAR(32)     NOT NULL                COMMENT '额度维度：HOURLY/DAILY',
    window_start DATETIME(3)     NOT NULL                COMMENT '统计窗口起点（整点/整日对齐）',
    used_amount  DECIMAL(38, 0)  NOT NULL DEFAULT 0      COMMENT '窗口内已使用金额（原始单位）',
    tx_count     INT             NOT NULL DEFAULT 0      COMMENT '窗口内交易笔数',
    updated_at   DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3) COMMENT '更新时间',
    created_at   DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '创建时间',
    PRIMARY KEY (id),
    UNIQUE KEY uk_quota_window (wallet_id, chain_code, asset_id, quota_scope, window_start),
    CHECK (used_amount >= 0)
) ENGINE = InnoDB COMMENT = '提币额度占用';

-- -----------------------------------------------------------------------------
-- 6. withdrawal_risk_record 提币风控结论
--    作用：风控输出的是“经认证的风险决策结果”，不直接控制 MPC 签名。
-- -----------------------------------------------------------------------------
CREATE TABLE withdrawal_risk_record (
    id             BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '主键 ID',
    withdrawal_no  VARCHAR(64)     NOT NULL                COMMENT '提币单号',
    risk_level     VARCHAR(32)     NOT NULL                COMMENT '风险等级：LOW/MEDIUM/HIGH/CRITICAL',
    risk_score     INT             NOT NULL DEFAULT 0      COMMENT '风险评分',
    decision       VARCHAR(32)     NOT NULL                COMMENT '决策：PASS/REVIEW/REJECT/FREEZE',
    rule_hits      VARCHAR(1024)            DEFAULT NULL   COMMENT '命中的规则列表（逗号分隔）',
    operator_id    VARCHAR(64)              DEFAULT NULL   COMMENT '人工复核人（自动决策为空）',
    created_at     DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '创建时间',
    PRIMARY KEY (id),
    KEY idx_withdrawal (withdrawal_no),
    KEY idx_decision_time (decision, created_at)
) ENGINE = InnoDB COMMENT = '提币风控结论';

-- -----------------------------------------------------------------------------
-- 7. ledger_account 会计科目
--    作用：复式记账科目。account_no 为幂等键（唯一），用户科目按
--          "{user_id}:{chain_code}:{asset_code}:{AVA|FRZ}" 生成，平台科目以 P: 前缀。
-- -----------------------------------------------------------------------------
CREATE TABLE ledger_account (
    id           BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '主键 ID',
    account_no   VARCHAR(64)     NOT NULL                COMMENT '科目编号，全局唯一，充当幂等键',
    account_name VARCHAR(128)    NOT NULL                COMMENT '科目名称',
    account_type VARCHAR(32)     NOT NULL                COMMENT '科目类型：USER_AVAILABLE/USER_FROZEN/PLATFORM_DEPOSIT_SUSPENSE/PLATFORM_WALLET_ASSET/PLATFORM_WITHDRAW_CLEARING/FEE_INCOME/CONSOLIDATION_IN_FLIGHT/WITHDRAWAL_IN_FLIGHT',
    owner_type   VARCHAR(32)     NOT NULL                COMMENT '归属类型：USER 用户 / PLATFORM 平台',
    user_id      BIGINT UNSIGNED          DEFAULT NULL   COMMENT '用户 ID；平台科目为 NULL',
    chain_code   VARCHAR(32)              DEFAULT NULL   COMMENT '链编码；跨链科目（手续费收入）可为 NULL',
    asset_id     BIGINT UNSIGNED NOT NULL                COMMENT '资产 ID',
    account_status VARCHAR(32)   NOT NULL DEFAULT 'ENABLED' COMMENT '状态：ENABLED/FROZEN/CLOSED',
    created_at   DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '创建时间',
    updated_at   DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3) COMMENT '更新时间',
    PRIMARY KEY (id),
    UNIQUE KEY uk_account_no (account_no),
    KEY idx_user_asset (user_id, asset_id),
    KEY idx_type_asset (account_type, asset_id)
) ENGINE = InnoDB COMMENT = '会计科目';

-- -----------------------------------------------------------------------------
-- 8. account_balance 科目余额
--    作用：账户余额快照，available_amount 由视图实时计算 = total - frozen。
--          冻结与扣减必须通过条件更新 + version 乐观锁完成。
-- -----------------------------------------------------------------------------
CREATE TABLE account_balance (
    id            BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '主键 ID',
    account_id    BIGINT UNSIGNED NOT NULL                COMMENT '科目 ID，关联 ledger_account.id',
    asset_id      BIGINT UNSIGNED NOT NULL                COMMENT '资产 ID，冗余便于按资产汇总',
    total_amount  DECIMAL(38, 0)  NOT NULL DEFAULT 0      COMMENT '总余额（原始单位）',
    frozen_amount DECIMAL(38, 0)  NOT NULL DEFAULT 0      COMMENT '冻结余额（原始单位）',
    version       BIGINT          NOT NULL DEFAULT 0      COMMENT '乐观锁版本号',
    updated_at    DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3) COMMENT '更新时间',
    created_at    DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '创建时间',
    PRIMARY KEY (id),
    UNIQUE KEY uk_account (account_id),
    KEY idx_asset (asset_id),
    CONSTRAINT ck_balance_nonneg CHECK (total_amount >= 0 AND frozen_amount >= 0),
    CONSTRAINT ck_frozen_le_total CHECK (frozen_amount <= total_amount)
) ENGINE = InnoDB COMMENT = '科目余额';

-- -----------------------------------------------------------------------------
-- 视图：科目可用余额（不落库，避免与 total/frozen 双写不一致）
-- -----------------------------------------------------------------------------
CREATE OR REPLACE VIEW v_account_balance AS
SELECT b.id                AS balance_id,
       b.account_id        AS account_id,
       a.account_no        AS account_no,
       a.account_type      AS account_type,
       a.owner_type        AS owner_type,
       a.user_id           AS user_id,
       a.chain_code        AS chain_code,
       b.asset_id          AS asset_id,
       b.total_amount      AS total_amount,
       b.frozen_amount     AS frozen_amount,
       b.total_amount - b.frozen_amount AS available_amount,
       b.version           AS version
FROM account_balance b
JOIN ledger_account a ON a.id = b.account_id;

-- -----------------------------------------------------------------------------
-- 9. ledger_transaction 账本事务
--    作用：一次业务动作 = 一个账本事务，借方合计必须等于贷方合计（CHECK 强制）。
--          (biz_type, biz_id) 唯一，保证同一业务动作只记账一次。
-- -----------------------------------------------------------------------------
CREATE TABLE ledger_transaction (
    id           BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '主键 ID',
    ledger_tx_no VARCHAR(64)     NOT NULL                COMMENT '账本事务编号，业务唯一',
    biz_type     VARCHAR(32)     NOT NULL                COMMENT '业务类型：DEPOSIT/WITHDRAWAL_FREEZE/WITHDRAWAL_SETTLE/WITHDRAWAL_RELEASE/WITHDRAWAL_REFUND/CONSOLIDATION/GAS_FUNDING/FEE/ADJUSTMENT',
    biz_id       VARCHAR(64)     NOT NULL                COMMENT '业务单据号（充值单/提币单/归集单）',
    chain_code   VARCHAR(32)     NOT NULL                COMMENT '链编码',
    asset_id     BIGINT UNSIGNED NOT NULL                COMMENT '资产 ID',
    entry_count  INT             NOT NULL                COMMENT '分录数量',
    debit_total  DECIMAL(38, 0)  NOT NULL                COMMENT '借方合计（原始单位）',
    credit_total DECIMAL(38, 0)  NOT NULL                COMMENT '贷方合计（原始单位）',
    tx_status    VARCHAR(32)     NOT NULL DEFAULT 'POSTED' COMMENT '状态：POSTED 已记账 / REVERSED 已冲正',
    posted_at    DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '记账时间',
    created_at   DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '创建时间',
    PRIMARY KEY (id),
    UNIQUE KEY uk_ledger_tx_no (ledger_tx_no),
    UNIQUE KEY uk_biz (biz_type, biz_id),
    KEY idx_asset_time (asset_id, posted_at),
    CONSTRAINT ck_ledger_balanced CHECK (debit_total = credit_total AND debit_total >= 0)
) ENGINE = InnoDB COMMENT = '账本事务（借贷平衡）';

-- -----------------------------------------------------------------------------
-- 10. ledger_entry 账本分录
--     作用：最小记账单元，direction + amount。科目净额必须与 account_balance 一致。
-- -----------------------------------------------------------------------------
CREATE TABLE ledger_entry (
    id                   BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '主键 ID',
    ledger_transaction_id BIGINT UNSIGNED NOT NULL               COMMENT '账本事务 ID',
    ledger_tx_no         VARCHAR(64)     NOT NULL                COMMENT '账本事务编号，冗余便于核对',
    account_id           BIGINT UNSIGNED NOT NULL                COMMENT '科目 ID',
    account_no           VARCHAR(64)     NOT NULL                COMMENT '科目编号，冗余便于核对',
    direction            VARCHAR(16)     NOT NULL                COMMENT '记账方向：DEBIT 借 / CREDIT 贷',
    amount               DECIMAL(38, 0)  NOT NULL                COMMENT '分录金额（原始单位）',
    remark               VARCHAR(256)             DEFAULT NULL   COMMENT '备注',
    created_at           DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '创建时间',
    PRIMARY KEY (id),
    KEY idx_tx (ledger_transaction_id),
    KEY idx_account (account_id, id),
    CONSTRAINT ck_entry_amount CHECK (amount > 0),
    CONSTRAINT ck_entry_direction CHECK (direction IN ('DEBIT', 'CREDIT'))
) ENGINE = InnoDB COMMENT = '账本分录';