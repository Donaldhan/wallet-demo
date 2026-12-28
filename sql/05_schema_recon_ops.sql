-- =============================================================================
-- CEX 自托管钱包 / 机构级数字资产托管平台
-- 05 对账域（Reconciliation）+ 运维安全域（Ops Security）+ 审计事件域（Audit & Outbox）
--
-- 三层核对：
--   1. 充值核对：deposit_event（链上事实） ↔ deposit_order（业务处理）
--   2. 账务核对：deposit_order / withdrawal_order ↔ ledger_transaction / ledger_entry
--   3. 钱包核对：链上地址余额 ↔ wallet_balance_snapshot.internal_balance ↔ 用户负债
-- =============================================================================

SET NAMES utf8mb4;
USE cex_custody;

DROP TABLE IF EXISTS outbox_event;
DROP TABLE IF EXISTS audit_log;
DROP TABLE IF EXISTS emergency_freeze_record;
DROP TABLE IF EXISTS system_switch;
DROP TABLE IF EXISTS wallet_balance_snapshot;
DROP TABLE IF EXISTS recon_break;
DROP TABLE IF EXISTS recon_task;

-- -----------------------------------------------------------------------------
-- 1. recon_task 对账任务
--    作用：按 链 × 资产 × 业务日期 触发核对，记录窗口与差异数量。
-- -----------------------------------------------------------------------------
CREATE TABLE recon_task (
    id            BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '主键 ID',
    task_no       VARCHAR(64)     NOT NULL                COMMENT '对账任务编号，全局唯一',
    recon_type    VARCHAR(32)     NOT NULL                COMMENT '核对类型：DEPOSIT 充值/ACCOUNTING 账务/WALLET 钱包余额/WITHDRAWAL 提币/CONSOLIDATION 归集',
    chain_code    VARCHAR(32)     NOT NULL                COMMENT '链编码',
    asset_id      BIGINT UNSIGNED NOT NULL                COMMENT '资产 ID',
    biz_date      DATE            NOT NULL                COMMENT '业务日期，按天滚动核对',
    window_start  DATETIME(3)     NOT NULL                COMMENT '核对窗口起点',
    window_end    DATETIME(3)     NOT NULL                COMMENT '核对窗口终点',
    task_status   VARCHAR(32)     NOT NULL                COMMENT '状态：PENDING/RUNNING/SUCCESS/FAILED',
    checked_count BIGINT          NOT NULL DEFAULT 0      COMMENT '核对记录数',
    break_count   BIGINT          NOT NULL DEFAULT 0      COMMENT '差异条数',
    started_at    DATETIME(3)              DEFAULT NULL   COMMENT '开始时间',
    finished_at   DATETIME(3)              DEFAULT NULL   COMMENT '结束时间',
    created_at    DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '创建时间',
    PRIMARY KEY (id),
    UNIQUE KEY uk_task_no (task_no),
    KEY idx_type_date (recon_type, biz_date)
) ENGINE = InnoDB COMMENT = '对账任务';

-- -----------------------------------------------------------------------------
-- 2. recon_break 对账差异池
--    作用：记录发现的不一致，禁止“静默自动冲正”，必须走人工或受控补偿流程。
-- -----------------------------------------------------------------------------
CREATE TABLE recon_break (
    id              BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '主键 ID',
    task_no         VARCHAR(64)     NOT NULL                COMMENT '对账任务编号',
    break_type      VARCHAR(32)     NOT NULL                COMMENT '差异类型：MISSING_DEPOSIT 漏单/DUPLICATE_CREDIT 重复入账/AMOUNT_MISMATCH 金额不一致/ORPHAN_CREDIT 无源入账/WALLET_BALANCE_DIFF 钱包余额差异/IN_FLIGHT_MISSING 在途丢失',
    biz_ref         VARCHAR(128)    NOT NULL                COMMENT '关联业务单号/交易哈希',
    chain_code      VARCHAR(32)     NOT NULL                COMMENT '链编码',
    asset_id        BIGINT UNSIGNED NOT NULL                COMMENT '资产 ID',
    expected_amount DECIMAL(38, 0)           DEFAULT NULL   COMMENT '应有金额',
    actual_amount   DECIMAL(38, 0)           DEFAULT NULL   COMMENT '实际金额',
    diff_amount     DECIMAL(38, 0)           DEFAULT NULL   COMMENT '差异金额',
    break_status    VARCHAR(32)     NOT NULL                COMMENT '状态：OPEN/INVESTIGATING/RESOLVED/IGNORED',
    detail          VARCHAR(2048)            DEFAULT NULL   COMMENT '差异详情',
    created_at      DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '创建时间',
    updated_at      DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3) COMMENT '更新时间',
    PRIMARY KEY (id),
    KEY idx_task (task_no, break_status),
    KEY idx_type (break_type, created_at)
) ENGINE = InnoDB COMMENT = '对账差异池';

-- -----------------------------------------------------------------------------
-- 3. wallet_balance_snapshot 钱包资产快照
--    作用：同时记录链上余额与内部账面余额，以及归集/提币在途与 Gas 余额。
--          统计口径：每个受控地址只统计一次，在途资金不得重复计入目标钱包。
-- -----------------------------------------------------------------------------
CREATE TABLE wallet_balance_snapshot (
    id               BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '主键 ID',
    wallet_id        BIGINT UNSIGNED NOT NULL                COMMENT '钱包 ID',
    chain_code       VARCHAR(32)     NOT NULL                COMMENT '链编码',
    asset_id         BIGINT UNSIGNED NOT NULL                COMMENT '资产 ID',
    snapshot_type    VARCHAR(32)     NOT NULL                COMMENT '快照类型：ONCHAIN 链上/INTERNAL 内部账面',
    onchain_balance  DECIMAL(38, 0)  NOT NULL DEFAULT 0      COMMENT '链上余额（BTC 为可用 UTXO 合计）',
    internal_balance DECIMAL(38, 0)  NOT NULL DEFAULT 0      COMMENT '内部账面余额',
    in_flight_amount DECIMAL(38, 0)  NOT NULL DEFAULT 0      COMMENT '在途金额（归集/提币），不得计入目标钱包余额',
    gas_balance      DECIMAL(38, 0)  NOT NULL DEFAULT 0      COMMENT '原生币 Gas/手续费余额（用于 ERC20/SPL 归集可行性判断）',
    snapshot_at      DATETIME(3)     NOT NULL                COMMENT '快照时间',
    created_at       DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '创建时间',
    PRIMARY KEY (id),
    UNIQUE KEY uk_wallet_asset_snapshot (wallet_id, asset_id, snapshot_type, snapshot_at),
    KEY idx_chain_asset (chain_code, asset_id, snapshot_at)
) ENGINE = InnoDB COMMENT = '钱包资产核对快照';

-- -----------------------------------------------------------------------------
-- 4. system_switch 系统开关
--    作用：全局/单链/单钱包/单业务级开关，支撑分级熔断（保留链上扫描与监控）。
-- -----------------------------------------------------------------------------
CREATE TABLE system_switch (
    id            BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '主键 ID',
    switch_code   VARCHAR(64)     NOT NULL                COMMENT '开关编码，全局唯一，如 WITHDRAWAL_ENABLED',
    switch_name   VARCHAR(128)    NOT NULL                COMMENT '开关名称',
    scope_type    VARCHAR(32)     NOT NULL DEFAULT 'GLOBAL' COMMENT '作用范围：GLOBAL/CHAIN/WALLET/BUSINESS',
    scope_value   VARCHAR(64)     NOT NULL DEFAULT '*'    COMMENT '范围取值：GLOBAL 为 *，其他为链编码/钱包编码/业务类型',
    switch_status VARCHAR(8)      NOT NULL DEFAULT 'ON'   COMMENT '状态：ON 开启（业务可执行）/OFF 关闭（熔断）',
    reason        VARCHAR(512)             DEFAULT NULL   COMMENT '变更原因',
    updated_by    VARCHAR(64)              DEFAULT NULL   COMMENT '最后操作人',
    created_at    DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '创建时间',
    updated_at    DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3) COMMENT '更新时间',
    PRIMARY KEY (id),
    UNIQUE KEY uk_switch_scope (switch_code, scope_type, scope_value),
    CONSTRAINT ck_switch_status CHECK (switch_status IN ('ON', 'OFF'))
) ENGINE = InnoDB COMMENT = '系统开关（分级熔断）';

-- -----------------------------------------------------------------------------
-- 5. emergency_freeze_record 紧急冻结记录
--    作用：记录熔断触发与解除全过程；熔断不清空链上扫描与资产监控能力。
-- -----------------------------------------------------------------------------
CREATE TABLE emergency_freeze_record (
    id                 BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '主键 ID',
    freeze_no          VARCHAR(64)     NOT NULL                COMMENT '冻结事件编号，全局唯一',
    scope_type         VARCHAR(32)     NOT NULL                COMMENT '范围：GLOBAL/CHAIN/WALLET',
    scope_value        VARCHAR(64)     NOT NULL                COMMENT '范围取值',
    trigger_reason     VARCHAR(512)    NOT NULL                COMMENT '触发原因',
    trigger_source     VARCHAR(64)     NOT NULL                COMMENT '触发来源：MONITOR 监控/OPERATOR 人工/MPC MPC 异常',
    frozen_operations  VARCHAR(512)    NOT NULL                COMMENT '被暂停的操作清单（逗号分隔）',
    freeze_status      VARCHAR(32)     NOT NULL                COMMENT '状态：ACTIVE 生效中/RELEASED 已解除',
    triggered_by       VARCHAR(64)     NOT NULL                COMMENT '触发人/系统',
    triggered_at       DATETIME(3)     NOT NULL                COMMENT '触发时间',
    released_by        VARCHAR(64)              DEFAULT NULL   COMMENT '解除人',
    released_at        DATETIME(3)              DEFAULT NULL   COMMENT '解除时间',
    created_at         DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '创建时间',
    PRIMARY KEY (id),
    UNIQUE KEY uk_freeze_no (freeze_no),
    KEY idx_status (freeze_status, scope_type)
) ENGINE = InnoDB COMMENT = '紧急冻结记录';

-- -----------------------------------------------------------------------------
-- 6. audit_log 通用审计日志
--    作用：记录关键对象变更前后快照，写入后仅追加、不可更新。
-- -----------------------------------------------------------------------------
CREATE TABLE audit_log (
    id              BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '主键 ID',
    biz_type        VARCHAR(32)     NOT NULL                COMMENT '业务对象类型：WALLET/ADDRESS/POLICY/WHITELIST/APPROVAL/KEY',
    biz_id          VARCHAR(128)    NOT NULL                COMMENT '业务对象标识',
    action          VARCHAR(32)     NOT NULL                COMMENT '动作：CREATE/UPDATE/DELETE/APPROVE/REJECT/FREEZE',
    operator_id     VARCHAR(64)     NOT NULL                COMMENT '操作人/服务身份',
    operator_ip     VARCHAR(64)              DEFAULT NULL   COMMENT '来源 IP',
    before_snapshot JSON                     DEFAULT NULL   COMMENT '变更前快照',
    after_snapshot  JSON                     DEFAULT NULL   COMMENT '变更后快照',
    result_code     VARCHAR(32)     NOT NULL DEFAULT 'OK'   COMMENT '结果码',
    created_at      DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '创建时间',
    PRIMARY KEY (id),
    KEY idx_biz (biz_type, biz_id, created_at),
    KEY idx_operator (operator_id, created_at)
) ENGINE = InnoDB COMMENT = '通用审计日志';

-- -----------------------------------------------------------------------------
-- 7. outbox_event 事务外盒
--    作用：业务库事务内写入事件，由独立发布器投递 Kafka，保证“入账”与“触发归集”
--          的最终一致性；消费端必须幂等。
-- -----------------------------------------------------------------------------
CREATE TABLE outbox_event (
    id             BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '主键 ID',
    event_id       VARCHAR(64)     NOT NULL                COMMENT '事件编号，全局唯一，消费端幂等键',
    aggregate_type VARCHAR(32)     NOT NULL                COMMENT '聚合类型：DEPOSIT/WITHDRAWAL/CONSOLIDATION/WALLET',
    aggregate_id   VARCHAR(64)     NOT NULL                COMMENT '聚合根标识（业务单号）',
    event_type     VARCHAR(64)     NOT NULL                COMMENT '事件类型：DepositCredited/WithdrawalSettled/ConsolidationRequested',
    topic          VARCHAR(128)    NOT NULL                COMMENT '目标 Kafka Topic',
    payload        JSON            NOT NULL                COMMENT '事件载荷',
    publish_status VARCHAR(32)     NOT NULL DEFAULT 'NEW'  COMMENT '状态：NEW 待发布/PUBLISHED 已发布/FAILED 发布失败',
    retry_count    INT             NOT NULL DEFAULT 0      COMMENT '重试次数',
    next_retry_at  DATETIME(3)              DEFAULT NULL   COMMENT '下次重试时间',
    published_at   DATETIME(3)              DEFAULT NULL   COMMENT '发布时间',
    created_at     DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '创建时间',
    PRIMARY KEY (id),
    UNIQUE KEY uk_event_id (event_id),
    KEY idx_status_retry (publish_status, next_retry_at),
    KEY idx_aggregate (aggregate_type, aggregate_id)
) ENGINE = InnoDB COMMENT = '事务外盒事件';