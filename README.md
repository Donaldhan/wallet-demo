# CEX 自托管钱包（Custody Platform）实现方案

本仓库把两份架构设计文档落地为一套**可执行的数据库契约 + 关键实现说明 + 可回归验证脚本**：

- [CEX 充值、提币与钱包安全架构设计](doc/CEX%20%E5%85%85%E5%80%BC%E3%80%81%E6%8F%90%E5%B8%81%E4%B8%8E%E9%92%B1%E5%8C%85%E5%AE%89%E5%85%A8%E6%9E%B6%E6%9E%84%E8%AE%BE%E8%AE%A1.md)
- [CEX 自托管钱包架构：大型交易所级设计方案](doc/CEX%20%E8%87%AA%E6%89%98%E7%AE%A1%E9%92%B1%E5%8C%85%E6%9E%B6%E6%9E%84%EF%BC%9A%E5%A4%A7%E5%9E%8B%E4%BA%A4%E6%98%93%E6%89%80%E7%BA%A7%E8%AE%BE%E8%AE%A1%E6%96%B9%E6%A1%88.md)

技术口径：MySQL 8.0 / utf8mb4_0900_ai_ci / InnoDB，金额一律 `DECIMAL(38,0)` 原始最小单位。

---

## 一、架构边界

| 边界 | 职责 | 不应做的事 |
| --- | --- | --- |
| 钱包系统 | 链上资产的控制权：地址、密钥、交易构建、签名、广播 | 决定用户余额 |
| Ledger | 交易所内部资产权益的复式记账 | 直接操作链上资金 |
| 签名平台 | 独立解析交易、策略校验、审批绑定、MPC 签名 | 信任业务系统传入的摘要 |
| 对账系统 | 链上 ↔ 业务 ↔ 账本三层核对 | 静默冲正已入账数据 |

三条必须成立的不变式：

1. **充值入账只发生一次**：唯一键 `(chain_code, tx_hash, event_index, asset_id)`。
2. **归集不改变用户权益**：归集是平台钱包间资产迁移，只产生在途/清算分录，不对用户二次入账。
3. **签名只针对已授权摘要**：授权绑定摘要 + 钱包 + 策略版本 + 有效期，一次性使用。

---

## 二、目录结构

```
sql/                              生产 DDL 与初始数据（按领域分文件）
  01_schema_asset_wallet.sql      资产配置域 + 钱包域
  02_schema_key_signing.sql       密钥域 + 签名域
  03_schema_chain_deposit.sql     链上交易域 + 链资源域 + 充值域
  04_schema_transfer_ledger.sql   归集域 + 提币域 + 账本域
  05_schema_recon_ops.sql         对账域 + 运维安全域 + 审计事件域
  06_init_data.sql                3 链 / 5 资产 / 12 密钥集 / 科目与期初账 / 策略
verify/                           验证套件（事务内断言，执行后回滚）
  00_assert_framework.sql         断言与模拟服务的过程
  01..12_vXX_*.sql                12 个核心业务用例
  run_all.sh                      一键：删库 -> 建表 -> 初始化 -> 跑用例
```

## 三、快速开始

```bash
# 默认连接 root@127.0.0.1:3306（可用环境变量覆盖）
bash verify/run_all.sh

DB_HOST=127.0.0.1 DB_PORT=3306 DB_USER=root DB_PASS=secret bash verify/run_all.sh
bash verify/run_all.sh --no-reset       # 不删库，仅重建表与数据
```

期望输出：

```
[3/3] 执行核心业务验证用例
  - 01_v01_address_idempotent.sql      PASS
  ...
  - 12_v12_reconciliation.sql          PASS
 结果: PASS=12  FAIL=0
```

`sql/` 中的 DDL 可直接单独执行（脚本自带 `DROP TABLE IF EXISTS`，可重复运行）。
`verify/` 中的用例全部在 `START TRANSACTION ... ROLLBACK` 内执行，不改动初始数据。

上面的命令验证的是**数据库契约**。若要验证代码侧（链编解码 / MPC 协议 / 三个后台进程），
见第九章「代码实现」与 `verify/run_code_checks.sh`：

```bash
bash verify/run_code_checks.sh      # 构建 + 76 个用例 + demo 全链路，无需数据库
```

---

## 四、业务领域划分

### 4.1 领域清单（13 个限界上下文 / 45 张表）

| # | 领域 | 职责 | 表 |
| --- | --- | --- | --- |
| 1 | 资产配置域 | 链、业务资产、链上资产实例、确认策略 | `blockchain_network` `asset` `chain_asset` |
| 2 | 钱包域 | 安全域、钱包实例、地址、地址支持资产 | `wallet_domain` `wallet` `wallet_address` `wallet_address_asset` |
| 3 | 密钥域 | 密钥元数据、MPC 参与方、密钥仪式、使用审计 | `key_set` `key_participant` `key_ceremony` `key_usage_audit` |
| 4 | 签名域 | 策略、交易意图、审批、一次性授权、签名请求、MPC 会话 | `signing_policy` `transaction_intent` `transaction_approval` `transaction_approval_record` `signing_authorization` `sign_request` `mpc_sign_session` `mpc_sign_participant_record` `sign_audit_log` |
| 5 | 链上交易域 | 交易生命周期、广播尝试、扫描游标 | `chain_transaction` `transaction_broadcast_attempt` `chain_scan_checkpoint` |
| 6 | 链资源域 | BTC UTXO、ETH Nonce、SOL Blockhash | `wallet_utxo` `wallet_nonce` `wallet_blockhash` |
| 7 | 充值域 | 原始链上事件、充值订单 | `deposit_event` `deposit_order` |
| 8 | 归集域 | 归集策略、归集订单（含 Gas Funding） | `consolidation_policy` `consolidation_order` |
| 9 | 提币域 | 提币订单、白名单、额度、风控结论 | `withdrawal_order` `withdrawal_whitelist` `withdrawal_quota_usage` `withdrawal_risk_record` |
| 10 | 账本域 | 科目、余额、事务、分录 | `ledger_account` `account_balance` `ledger_transaction` `ledger_entry` + 视图 `v_account_balance` |
| 11 | 对账域 | 对账任务、差异池、钱包余额快照 | `recon_task` `recon_break` `wallet_balance_snapshot` |
| 12 | 运维安全域 | 分级开关与熔断记录 | `system_switch` `emergency_freeze_record` |
| 13 | 审计事件域 | 不可变审计、Outbox | `audit_log` `outbox_event` |

### 4.2 依赖方向

```
资产配置域 ← 钱包域 ← 密钥域
                 ↑
            充值域 / 归集域 / 提币域 → 签名域 → 链上交易域
                 ↓                          ↓
              账本域 ←──────────────────────┘
                 ↑
              对账域 ← 链资源域（UTXO/Nonce/Blockhash）
```

- 充值/归集/提币只依赖「账本域 + 签名域 + 链上交易域」的接口，不直接接触密钥。
- 链资源域被链上交易域独占，三类资源生命周期与并发控制方式不同，禁止合并建模。
- 对账域只读其他域，出现差异写入 `recon_break`，不自动修改业务或账本数据。

---

## 五、核心模型说明

### 5.1 资产与钱包

| 模型 | 关键设计 |
| --- | --- |
| `blockchain_network` | `chain_code` 全局唯一业务标识；`confirm_blocks` + `finality_type` 区分区块深度与链级最终性 |
| `asset` | 业务资产（USDT 跨链只有一个 ID） |
| `chain_asset` | 资产 × 链实例；原生资产 `contract_address='NATIVE'`；承载充值/提币开关与最小金额 |
| `wallet_domain` | 五层安全域：DEPOSIT / HOT / WARM / COLD / RECOVERY，含安全等级与网络区 |
| `wallet` | 一条链 + 一个安全域 + 一套密钥集；热钱包可按 `-001/-002/-003` 多实例并行 |
| `wallet_address` | 用户充值地址 `user_id` 非空；平台地址 `user_id` 为空；`key_version` 支持密钥轮换追溯 |
| `wallet_address_asset` | 一个 ETH 地址同时支持 ETH/USDT/USDC，不重复建地址 |

### 5.2 密钥与签名

| 模型 | 关键设计 |
| --- | --- |
| `key_set` | `threshold_m / participant_n`、`algorithm / curve_name`（BTC/ETH=secp256k1 ECDSA，SOL=Ed25519 EdDSA）、`derivation_scheme` |
| `key_participant` | 参与方独立安全域 + `hsm_key_reference`（HSM 对象引用，**不含分片**） |
| `transaction_intent` | 签名的唯一入口；`transaction_digest` 由签名平台独立解析后写入 |
| `signing_authorization` | 一次性授权；绑定 `transaction_digest + wallet_id + policy_version + expires_at` |
| `sign_request` | `request_id` 幂等；`intent_id` 唯一，一个意图只签名一次 |
| `mpc_sign_session` / `mpc_sign_participant_record` | 只存会话元数据与 HSM 操作号，禁止落库随机数与预计算材料 |

### 5.3 账本（复式记账）

| 科目类型 | 借贷性质 | 用途 |
| --- | --- | --- |
| `USER_AVAILABLE` / `USER_FROZEN` | 负债类（贷方记增） | 用户可用 / 冻结权益 |
| `PLATFORM_WALLET_ASSET` | 资产类（借方记增） | 平台链上资产 |
| `PLATFORM_DEPOSIT_SUSPENSE` | 资产类 | 充值暂记（已收未入账） |
| `PLATFORM_WITHDRAW_CLEARING` | 负债类 | 提币清算（已扣用户、未付链上） |
| `CONSOLIDATION_IN_FLIGHT` / `WITHDRAWAL_IN_FLIGHT` | 资产类 | 归集 / 提币在途 |
| `FEE_INCOME` | 权益类 | 手续费收入 |

`ledger_transaction` 带 `CHECK (debit_total = credit_total)`，`UNIQUE(biz_type, biz_id)` 保证一个业务动作只记账一次。
`account_balance` 只存 `total_amount / frozen_amount`，可用余额由视图 `v_account_balance` 实时计算，避免双写不一致。

### 5.4 金额与标识约定

- 金额：`DECIMAL(38,0)`，原始最小单位（satoshi / wei / lamport / token base unit），应用层用 `BigInteger`。
- 链引用：统一 `chain_code`，不跨域依赖自增主键。
- 业务编号：`deposit_no / withdrawal_no / consolidation_no / ledger_tx_no / request_id / intent_id` 均唯一，作为幂等键。
- 并发：关键对象带 `version`（钱包、提币单）或 `lock_version`（UTXO），状态变更必须条件更新。
- 不建跨表外键：各域可独立拆库，完整性由唯一键 + 应用层 + 验证脚本保证。

---

## 六、关键实现

### 6.1 充值（Deposit）

```
扫描区块 → deposit_event（链上事实）
        → 按 (chain, tx_hash, event_index, asset) 匹配/创建 deposit_order
        → 确认数达标（DETECTED → CONFIRMING → CONFIRMED）
        → 同一事务：deposit_order(CREDITED) + ledger_transaction + ledger_entry + account_balance + outbox_event
        → Outbox 投递，异步触发归集
```

- 扫描游标与入账状态分离：`chain_scan_checkpoint` 只管扫到哪，`deposit_order` 只管入账到哪。链重组时未入账可回退 `ORPHANED`，已入账只能生成 `recon_break`。
- 扫描器每轮先比对游标区块哈希：不一致即回退 `reorgDepth` 个区块重扫（实现见第十五章）。
- 确认门控用条件更新实现：`WHERE deposit_status='CONFIRMING' AND confirmations >= required_confirmations`。

### 6.2 归集（Consolidation）

```
CREATED → CHECKING_BALANCE → CHECKING_FEE
        → (Token 且 Gas 不足) WAITING_GAS → GAS_FUNDING 订单 → READY_TO_SIGN
        → SIGNING → BROADCASTING → PENDING_CONFIRMATION → SUCCESS
异常：FAILED / REJECTED / EXPIRED / NEEDS_RECONCILIATION
```

- Gas 前置校验在 SQL 中体现为：只有当 `gas_balance > 0` 或订单本身就是 `GAS_FUNDING` 时才允许进入 `READY_TO_SIGN`。
- BTC 归集走 `wallet_utxo` CAS 锁定；ETH 走 `wallet_nonce` 唯一占用；SOL 走 `wallet_blockhash` 有效期。
- 广播超时不等于失败：`transaction_broadcast_attempt` 记录每次节点结果，按哈希/Nonce 反查后再决定是否替换。

### 6.3 提币（Withdrawal）

```
CREATED → RISK_CHECKING → FROZEN → APPROVING → APPROVED → PROCESSING → COMPLETED
失败：REJECTED / FAILED / CANCELED
```

账务四步（对应四条 `ledger_transaction`，`biz_type` 区分）：

| 步骤 | 分录 |
| --- | --- |
| 冻结 | 借 用户可用 / 贷 用户冻结 |
| 结算 | 借 用户冻结 / 贷 提币清算 |
| 链上支付 | 借 提币清算 / 贷 平台钱包资产 |
| 手续费 | 借 提币清算 / 贷 手续费收入 |

- 业务订单状态与链上交易状态分离，`chain_transaction` 与 `transaction_intent` 1:N，支持同 Nonce 替换（RBF）。
- `withdrawal_no` + `client_request_id` 双幂等键。
- 熔断：`system_switch` 为 OFF 时，状态推进的条件更新必须返回 0 行（验证用例 V07）。

### 6.4 签名（Signing）

```
业务提交 Transaction Intent
  → 链适配器构建未签名交易
  → 签名平台独立解码，重算 transaction_digest
  → Policy Engine 四层校验（钱包/资产/地址/交易 + 限额）
  → Approval（自动或多人，审批摘要 = 交易摘要）
  → 签发一次性 signing_authorization
  → MPC 参与方 + HSM 联合签名
  → 独立 Broadcast Service 广播
```

签名前必须成立：`authorization.transaction_digest = intent.transaction_digest`、钱包一致、策略版本一致、未过期、未使用（验证用例 V11）。

### 6.5 对账（Reconciliation）

| 层级 | 核对内容 | 差异类型 |
| --- | --- | --- |
| 充值核对 | `deposit_event` ↔ `deposit_order` | `MISSING_DEPOSIT` / `ORPHAN_CREDIT` |
| 账务核对 | 业务订单 ↔ `ledger_transaction` | `DUPLICATE_CREDIT` / `AMOUNT_MISMATCH` |
| 钱包核对 | `wallet_balance_snapshot.onchain_balance` ↔ `internal_balance` ↔ 用户负债 | `WALLET_BALANCE_DIFF` / `IN_FLIGHT_MISSING` |

```
平台链上总资产 = Σ 每个受控地址链上余额（每个地址只统计一次）
平台净资产     = 平台链上总资产 − 用户负债
```

归集在途的 100 USDT 仍归属来源充值地址，**不得同时计入温钱包余额**（验证用例 V12）。

### 6.6 分域策略与熔断

- 四层限额：钱包级（`wallet.max_balance`）、资产级（`chain_asset.min_*`）、地址级（`withdrawal_whitelist` + 冷静期）、交易级（`signing_policy.single/hourly/daily_limit`）。
- `withdrawal_quota_usage` 按 `(wallet, chain, asset, HOURLY/DAILY, window_start)` 唯一，签名前校验。
- 熔断分级：`system_switch` 支持 GLOBAL / CHAIN / WALLET / BUSINESS 四种 scope；`emergency_freeze_record` 留痕。熔断保留链上扫描与资产监控。

---

## 七、验证用例矩阵

| 用例 | 覆盖的设计要求 | 关键断言 |
| --- | --- | --- |
| V01 | 充值地址分配幂等、平台地址与用户地址分离 | 重复申请返回同一地址；`(user_id, chain_code, address_type)` 唯一 |
| V02 | 充值事件幂等 | 同事件第二次入账返回 1062；同交易不同 `event_index` 可分别入账 |
| V03 | 入账原子性 + 借贷平衡 + Outbox | 借贷合计相等；科目余额 = 分录净额；重复记账被拦 |
| V04 | 确认数门控与状态机 | 确认数不足时两次条件更新均 0 行；达标后正常推进 |
| V05 | 链重组处理 | 未入账可回退；已入账禁止改状态并生成 `recon_break` |
| V06 | 提币冻结 / 结算 / 释放 / 超额防护 | 四套分录；可用余额回滚正确；超额冻结 0 行 |
| V07 | 提币状态机 + 双幂等 + 熔断 | 非法跃迁 0 行；重复单号/请求号 1062；开关 OFF 不可推进 |
| V08 | BTC UTXO 并发锁定 | 第二次 CAS 0 行；锁定方不可被覆盖；非锁定方无法推进状态 |
| V09 | ETH Nonce 分配与替换交易 | 同 Nonce 重复占用 1062；同 Nonce 可存在多笔交易但仅一笔 CONFIRMED |
| V10 | 归集 Gas Funding | 无 Gas 不得 `READY_TO_SIGN`；补 Gas 后方可推进；未就绪无签名请求 |
| V11 | 签名授权绑定与防重放 | 金额/地址/策略版本/有效期任一变化即失效；授权一次性 |
| V12 | 三层对账与资产核算 | 漏单/无源入账可识别；在途不重复计入；净资产 = 总资产 − 用户负债 |

运行结果（本地 MySQL 实测）：`PASS=12 FAIL=0`，用例可重复执行且不留残留数据。

---

## 八、与设计文档的映射

| 设计文档章节 | 落地实现 |
| --- | --- |
| 一、整体架构 / 二、链与资产模型 | 资产配置域 3 表；`chain_asset` 区分链上资产实例 |
| 三、钱包体系（热/温/冷） | 钱包域 4 表 + 五层 `wallet_domain`；`wallet_purpose` 区分钟钱包子角色 |
| 四、充值系统 | 充值域 2 表 + `chain_scan_checkpoint`；确认状态机与幂等键 |
| 五、自动归集 | 归集域 2 表 + `wallet_utxo` CAS + Gas Funding 状态 |
| 六、提币系统 | 提币域 4 表 + `chain_transaction` 1:N + 账本四步分录 |
| 七、签名系统安全 | 密钥域 4 表 + 签名域 9 表；两阶段授权与独立摘要校验 |
| 八、钱包安全体系 | `system_switch` 分级熔断 + `emergency_freeze_record` + 网络区字段 |
| 九、数据库核心模型 | 45 表覆盖资产/钱包/充值/归集/提币/签名/账本 |
| 十、一致性与资金核对 | 对账域 3 表 + 三层核对查询（V12） |
| 十一、技术实现 | Outbox、Kafka Topic、多区域字段（`region_code`） |

---

## 九、代码实现（多模块工程）

数据库契约之外，仓库同时给出**可直接运行的 Java 实现**，覆盖扫描器 / 广播器 / Outbox 三个进程、
三条链的交易构建与解码、以及 MPC 阈值签名协议。

```
custody-core        金额/状态机/错误码/链适配 SPI（无第三方依赖）
  Chain  SignatureScheme  Hashing  Amounts  Ids  StateMachines
  chain/ AddressCodec FeeEstimator TransferRequest UtxoRef UnsignedTx
         DecodedTx TxBuilder TxDecoder ChainRpc ChainScanner ChainNode ChainAdapter
custody-chains      BTC / EVM / SOL 交易构建与解码 + 真实节点实现
  btc/ BtcTx Bip143 Psbt BtcAddressCodec BtcTxBuilder BtcTxDecoder BtcFeeEstimator BtcAdapter
  evm/ Rlp EvmTxBuilder EvmTxDecoder EvmAddressCodec EvmFeeEstimator EvmAdapter
  sol/ SolMessage SolTx SolPrograms SolTxBuilder SolTxDecoder SolAddressCodec SolAdapter
  rpc/ JsonRpcTransport HttpJsonRpcTransport JsonRpcException NodeConfig TokenAssets
       BitcoinCoreNode EvmJsonRpcNode SolanaJsonRpcNode ChainNodeFactory
  Bytes Base58 Digests Secp256k1 Ed25519Ops ChainRegistry
custody-mpc         密钥仪式与阈值签名
  FeldmanVss DkgCoordinator ShareRefresh Paillier Mta ThresholdEcdsa FrostEd25519
  Group Secp256k1Group Ed25519Group KeyShare SoftwareHsm
custody-platform    业务编排与进程
  domain/ Ledger Deposit Withdrawal Consolidation ChainTx OutboxEvent ChainResource Wallet
  repository/ 6 个接口 + InMemory 实现（幂等键、UTXO CAS、Nonce 单调分配、Outbox SKIP LOCKED 语义）
  service/ LedgerService DepositService WithdrawalService ConsolidationService
           PolicyEngine SigningService TransferVerifier KeyService
  node/ MockChainNode（本地出块，模拟节点）
  worker/ ScannerWorker BroadcasterWorker OutboxPublisherWorker
  CustodyEngine（装配体，唯一对外入口）
custody-app         Spring Boot 启动器 + 按角色拉起进程 + 节点配置绑定 + 演示链路
```

### 9.1 运行

```bash
# 需要 JDK 17
export JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-17.jdk/Contents/Home

mvn -q -DskipTests install                      # 构建全部模块
mvn test                                        # 76 个用例：链编解码 / 节点实现 / MPC / 全链路
mvn -pl custody-app spring-boot:run             # 默认角色 demo，跑通充值->归集->提币

# 任一角色单独起进程
mvn -pl custody-app spring-boot:run -Dspring-boot.run.arguments=--custody.role=scanner
mvn -pl custody-app spring-boot:run -Dspring-boot.run.arguments=--custody.role=broadcaster
mvn -pl custody-app spring-boot:run -Dspring-boot.run.arguments=--custody.role=outbox
```

`demo` 角色的实际输出（本地实测）：

```
充值地址 0x846A...dF6A  热钱包 0x9695...E05bF
充值订单 DEP-... 状态 CREDITED 金额 5000000000000000000
归集订单 CS-...  状态 SUCCESS
提币订单 WD-...  状态 COMPLETED
用户可用余额 4000000000000000000 wei
手续费收入 10000000000000000 wei
热钱包余额 1000000000000000000 wei
Outbox 事件 2 条，已投递 2 条
```

---

## 十、三个后台进程

| 进程 | 入口 | 一轮做什么 | 幂等/安全保证 |
| --- | --- | --- | --- |
| 区块扫描器 | `ScannerWorker.runOnce` | 从 `chain_scan_checkpoint` 之后逐块扫描，写 `deposit_event`；BTC 同步写穿 `wallet_utxo`；推进确认数，达标入账 | 游标正常只前进，重组时按 `reorgDepth` 显式回退；事件唯一键 `(chain, txHash, eventIndex, asset)`；已入账事件回滚时保留，避免重扫重复入账 |
| 广播器 | `BroadcasterWorker.runOnce` | `PENDING -> BROADCAST` 真正提交节点；`BROADCAST -> CONFIRMED` 轮询确认数 | 每次广播都写 `broadcast_attempt`；节点暂不认识交易时**不判失败**，只累计 NOT_FOUND 次数 |
| Outbox 投递 | `OutboxPublisherWorker.runOnce` | `claimBatch` 取一批未投递事件，交给 handler，成功后标记已投递 | 取事件即占用（对应 `SELECT ... FOR UPDATE SKIP LOCKED`）；失败只增加重试计数，不丢事件 |

三者通过仓储协作，互不直接调用：扫描器只写充值域，广播器只写链上交易域并回调业务完成，
Outbox 只做事件外发。`CustodyEngine` 负责把它们装配起来，演示/测试通过 `scanOnce / broadcastOnce /
publishOutboxOnce` 手动驱动，生产环境由 `RoleRunner` 按角色循环驱动。

---

## 十一、链交易构建与解码

| 链 | 构建产物 | 送入签名的字节 | 解码与验签 |
| --- | --- | --- | --- |
| BTC | BIP-174 PSBT（global `unsigned_tx`、input `witness_utxo`/`sighash_type`、专有字段 `0xFC` 携带签名公钥） | 每个输入一个 32 字节 BIP-143 sighash（`SIGHASH_ALL`） | 解析原始交易，按 prevout 金额重算 BIP-143 摘要并 ECDSA 验签，计算 txid 与手续费 |
| EVM | `0x02 || rlp([chainId, nonce, maxPriorityFee, maxFee, gasLimit, to, value, data, accessList])` | `keccak256(上述负载)` | 解析 12 字段，用前 9 字段复原摘要，`ecrecover` 还原发送方并校验 chainId/nonce |
| SOL | Versioned Transaction v0 消息（`0x80` 版本前缀 + header + keys + blockhash + instructions + lookups） | 完整消息字节（Ed25519 直接签名，不做哈希） | 解析签名与消息，对消息字节做 Ed25519 验签，反解 System.Transfer / Token.Transfer |

关键设计：

- **构建与签名严格两段**：`TxBuilder.build()` 产出确定性 payload 与 `signPayloads`，`assemble()` 只做签名回填。
- **解码器不信任输入**：`SigningService` 用 `TxDecoder.decodeUnsigned()` 独立还原收款地址、金额、合约、chainId、nonce，
  再与业务单逐项比对（`TransferVerifier`），全部一致才签发一次性授权。
- **组装后再验一次**：`assemble()` 的结果必须能通过 `decodeSigned()` 验签，否则整笔失败。
- SOL 的 SPL 转账使用派生 ATA（`SolPrograms.associatedTokenAccount`），解码侧同样由业务收款地址派生后比对，
  演示实现假设目标 ATA 已存在，不附带 `CreateIdempotentATA` 指令。
- PSBT 容器与 BIP-143 摘要按规范自实现（bitcoinj 0.16.3 的 PSBT API 不支持外部密钥签名），
  地址编解码仍复用 bitcoinj 的 bech32/base58check。

---

## 十二、MPC 密钥体系与安全边界

### 12.1 协议

| 环节 | 实现 | 关键点 |
| --- | --- | --- |
| DKG | `FeldmanVss` + `DkgCoordinator` | 每个参与方分发一个 t-1 次多项式，公开系数承诺；分片自行校验，公钥 = 各常数项承诺之和 |
| 分片刷新 | `ShareRefresh` | 分发常数项为 0 的多项式叠加到旧分片，公钥不变、旧分片立即失效 |
| MtA | `Paillier` + `Mta` | 接收方持 Paillier 私钥，`Enc(a)^b · Enc(-β)` 解密后得到 `α`，满足 `α + β = a·b` |
| 阈值 ECDSA | `ThresholdEcdsa` | `δ=kγ` 通过两次 MtA 拆分，`R=Γδ⁻¹=(1/k)G`，`s=mk+r(kx)`，产物为 64 字节 low-S 签名 |
| 阈值 Ed25519 | `FrostEd25519` | binding factor `ρ_i` 聚合 nonce，`z_i=d_i+ρ_i e_i+λ_i c x_i`，产物是**标准 Ed25519 签名** |
| 分片存放 | `SoftwareHsm` | AES-256-GCM 密封，AAD 绑定 `keySetId:participantId`，跨密钥集解密直接失败 |

正确性不靠"自家验签器自证"：测试里阈值 ECDSA 的 `(r,s)` 交给 BouncyCastle 的 `ECDSASigner` 验证，
阈值 Ed25519 的 `(R,S)` 交给 BouncyCastle 的 RFC 8032 实现验证，均通过。

### 12.2 明确的安全边界（重要）

- 当前是**演示级 honest-but-curious 实现**：只保证协议数学与消息流正确，**没有**恶意安全所需的
  Paillier 范围证明、`δ` 掩码求逆、`Γ` 一致性证明，也**没有**常数时间实现与侧信道防护。
- `Mta` 的两个参与方在同一进程内顺序执行，协议消息与数学关系与线上一致，但传输层、重放防护、超时重试需要另做。
- 生产落地必须替换为经过审计的实现（GG18/GG20/CMP + FROST 正式版），并把分片放进真 HSM/加密机，
  对外只保留句柄（`key_participant.hsm_key_reference`），签名运算在安全边界内完成。
- 地址派生目前是「每个地址一套 DKG 密钥集」，用于演示"地址与密钥集一一对应"；
  生产应在钱包主密钥下用 BIP-32/BIP-44 派生，避免为每个用户跑一次 DKG。

---

## 十三、验证矩阵

### 13.1 Java 用例（`mvn test`，76 个；其中 3 个真实节点用例默认跳过）

| 模块 | 用例 | 断言重点 |
| --- | --- | --- |
| chains | `btcPsbtRoundTrip` | PSBT 构建→两输入签名→组装→解码验签通过；篡改字节后验签失败 |
| chains | `btcUnsignedDecodeMatchesIntent` | 未签名 PSBT 能独立还原 from/to/金额 |
| chains | `evmNativeEip1559RoundTrip` | EIP-1559 签名可 `ecrecover` 回发送方，nonce/chainId 一致 |
| chains | `evmErc20TransferRoundTrip` | calldata 中收款方与金额被正确解码，合约为 token 地址 |
| chains | `solNativeVersionedV0RoundTrip` | v0 消息序列化稳定，Ed25519 验签通过 |
| chains | `solSplTransferUsesAssociatedTokenAccount` | 收款方为派生 ATA，金额正确 |
| chains | `solMessageSerializationIsStable` | 同一请求字节完全一致，首字节为 `0x80` |
| chains | `BitcoinCoreNodeTest`（12） | 广播 hex、确认数/区块高度、mempool=0 确认、`-5` 区分不存在与缺 txindex、`verbosity=3` 与回退 2、UTXO CREATE/SPEND 事实、coinbase 跳过、scantxoutset/listunspent 余额、8 位精度断言 |
| chains | `EvmJsonRpcNodeTest`（7） | receipt 未出块=0 确认、`status=0x0`=reverted、原生/ERC20 余额、区块内原生转账与 Transfer 日志、日志过滤只带已配置合约 |
| chains | `SolanaJsonRpcNodeTest`（15） | base64 广播、`maxSupportedTransactionVersion=0`、finalized/confirmed(0)/processed/err 最终性映射、Token Program+Token-2022 余额、CPI innerInstruction 的 SOL/SPL 转账、账户关闭、失败交易、无指令余额变化不伪造付款方、跳过 slot 与 `-32004` 重试 |
| chains | `HttpJsonRpcTransportTest`（5） | Basic/Bearer 认证、5xx 重试、JSON-RPC error 不重试、4xx 转 `RPC_HTTP_ERROR` |
| chains | `RemoteNodeIntegrationTest`（3，默认跳过） | 设置 `BTC_RPC_URL` / `ETH_RPC_URL` / `SOL_RPC_URL` 后校验真实节点可达（只读高度） |
| mpc | `dkgSecp256k1SharesAreVerifiable` | 分片通过承诺校验，拉格朗日重构的私钥与公钥对应 |
| mpc | `thresholdEcdsaSignatureVerifiesWithStandardVerifier` | 阈值签名通过标准 secp256k1 验签且为 low-S |
| mpc | `thresholdEcdsaWorksWithAnyQualifiedSubset` | `{1,2}` 与 `{2,3}` 都能产出合法签名 |
| mpc | `thresholdEcdsaRejectsSubsetBelowThreshold` | 不足阈值直接拒绝 |
| mpc | `frostSignatureIsStandardEd25519` | FROST 产物通过 RFC 8032 验签 |
| mpc | `frostRejectsTamperedMessage` | 消息被篡改即验签失败 |
| mpc | `refreshKeepsPublicKeyAndInvalidatesMixedShares` | 刷新后公钥不变、旧分片失效 |
| mpc | `paillierIsAdditivelyHomomorphic` / `mtaSplitsProductAdditively` | 同态加/乘、`α+β=a·b` 精确成立 |
| mpc | `hsmSealsShareAndBindsToKeySet` | 密封可还原，跨密钥集解密失败 |
| platform | `depositIsScannedConfirmedAndCreditedExactlyOnce` | 重复扫描不重复入账，确认数门控生效 |
| platform | `withdrawalFlowsFromFreezeToCompletedOnChainConfirmation` | 冻结→结算→支付四段分录；完成后清算科目归零 |
| platform | `withdrawalIsIdempotentByClientRequestId` | 同请求号返回同一单 |
| platform | `withdrawalRejectsAddressOutsideWhitelist` | 白名单外地址拒绝 |
| platform | `withdrawalBeyondBalanceIsRejectedByLedger` | 余额不足由账本层拦截 |
| platform | `consolidationMovesPlatformAssetWithoutTouchingUserEquity` | 归集不改用户权益，在途科目归零 |
| platform | `outboxPublishesDepositEventAfterCredit` | 入账事件被投递且不会重复投递 |
| platform | `depositIsIngestedFromRealNodeBlock`（`RemoteNodeScanTest`） | ETH 换成真实 JSON-RPC 假节点后，扫描器仍能把区块事件写入充值域 |
| platform | `localMiningIsRejectedForRemoteChain` | 真实节点模式下 `mine` 抛 `NODE_NOT_MOCK`，不会静默降级 |
| platform | `reorgOrphansUncreditedDepositAndRewindsCursor` | 哈希变化后回退重扫，未入账订单 `ORPHANED`，分叉后 UTXO 作废 |
| platform | `creditedDepositMovesToReconciliationWithoutTouchingLedger` | 已入账订单转 `NEEDS_RECONCILIATION`，账本余额不变 |
| platform | `scanWritesThroughUtxoAndMarksSpend` | CREATE 写穿台账，SPEND 标记 `SPENT`，LOCKED 不被覆盖 |
| platform | `confirmationsGateUsesCurrentHeight` | UTXO 确认数按当前高度实时计算 |
| platform | `finalizedSettlesEvenWhenConfirmationsAreZero` | Solana finalized 即完成，不再依赖确认数 |
| platform | `confirmedButNotFinalizedKeepsWaiting` | confirmed 但未 finalized 时继续等待，不提前放行 |
| platform | `failedFinalityMarksChainTxFailedWithoutSettling` | `Finality=FAILED` 置 `chain_tx=FAILED` 且不回调业务完成 |

### 13.2 SQL 用例（`bash verify/run_all.sh`，12 个）

覆盖地址幂等、充值幂等与原子性、确认门控、链重组、提币四段分录、状态机与熔断、UTXO CAS、Nonce 分配、
Gas Funding、签名授权绑定、三层对账，详见第七章矩阵，本地实测 `PASS=12 FAIL=0`。

两套用例分工明确：SQL 套件验证**数据库契约与并发语义**，Java 套件验证**协议正确性与进程行为**。

---

## 十四、已知边界

- 未实现风控评分模型、Kafka Topic 拓扑、多区域部署编排、监控告警。
- 仓储默认内存实现（`InMemory`），MySQL 适配层未编写；表结构已在 `sql/` 中就绪，替换实现即可。
- 交易所对账单、用户资产快照、链上余额抓取（`wallet_balance_snapshot`）仍以 SQL 用例表达，未做成常驻任务。
- 重组回滚采用「固定深度整体回退重扫」：只保存最新区块哈希，无法精确定位分叉点，深于 `reorgDepth`（默认 6）的重组发现不了。
- 重组只把订单置 `ORPHANED` / `NEEDS_RECONCILIATION` 并保留已入账事件，不做账本自动冲正；分叉前创建、分叉后被花费的 UTXO 也不在自动回滚范围内。
- BTC 扫描依赖 `getblock verbosity=3`（Core 25+）还原消费方地址；回退到 `verbosity=2` 时 SPEND 事件只有 outpoint，金额记 0、来源留空。
- 未做 mempool 实时监听，未确认充值只在区块扫描后可见；也未建立 `txid → blockHash` 本地索引，缺 `txindex` 的节点会用 `NODE_NOT_INDEXED` 明确报错而不是静默当成「交易不存在」。
- Solana 只识别 System / Token / Token-2022 的 transfer 类指令；DEX、Mint/Burn、质押等只保留「账户余额变化」事实，不解释业务语义。
- Solana 未建立 `sol_transaction` / `sol_instruction` / `sol_token_account_delta` / `sol_slot_scan` 明细表，事件仍统一写 `deposit_event`。
- Solana 未使用 `getBlocks` 批量枚举 slot，扫描按 slot 逐个调用；未做扫描与落库异步解耦、节点故障切换与历史补扫。
- 真实节点接入是**单节点**实现，没有多节点轮询、故障切换与节点健康探测。
- 链上执行失败（EVM `status=0x0`、Solana `err!=null`）只会把 `chain_tx` 置为 `FAILED` 并告警，
  提币/归集的退款与重发仍需人工对账，未做自动补偿。

---

## 十五、真实节点接入

`ChainRpc` / `ChainScanner` 的默认实现是 `MockChainNode`（本地出块，零外部依赖）。把
`custody.node.mode` 改为 `remote` 即切换为真实节点，业务代码与三个后台进程完全不变。

### 15.1 实现位置与方法映射

| 链 | 实现类 | 广播 | 确认数/状态 | 余额 | 扫描 |
| --- | --- | --- | --- | --- | --- |
| BTC | `BitcoinCoreNode` | `sendrawtransaction` | `getrawtransaction(verbose)` + `getblockheader` | `scantxoutset`（默认）/ `listunspent` | `getblockhash` + `getblock(verbosity=3，回退 2)` |
| EVM | `EvmJsonRpcNode` | `eth_sendRawTransaction` | `eth_getTransactionReceipt` + `eth_blockNumber` | `eth_getBalance` / `eth_call(balanceOf)` | `eth_getBlockByNumber(full)` + `eth_getLogs(Transfer)` |
| SOL | `SolanaJsonRpcNode` | `sendTransaction(base64)` | `getSignatureStatuses`（映射 processed/confirmed/finalized） | `getBalance` / `getTokenAccountsByOwner`（含 Token-2022） | `getBlock(jsonParsed, maxSupportedTransactionVersion=0)` |

- BTC 扫描结果是 **UTXO 事实**而不是「转账」：每个 vout 一条 `UTXO_CREATE`（outpoint=`txid:vout`），
  每个 vin 一条 `UTXO_SPEND`（outpoint=前序输出）；coinbase 交易整笔跳过。
  地址不可解析的输出（多签、OP_RETURN）仍保留金额与脚本类型，不做丢弃。
- BTC / SOL 走自实现的 `HttpJsonRpcTransport`（`java.net.http` + Jackson）；EVM 走 web3j typed API。
- 金额换算全部使用 `BigDecimal`，BTC 用 `movePointRight(8).toBigIntegerExact()` 做精度断言，超过 8 位小数直接失败。
- EVM 的 ERC20 日志只按 `custody.node.tokens` 中配置的合约过滤；未配置的 Token 不入账，避免把未知资产记到错误科目。
- SOL 的扫描游标使用 **slot**（`getSlot` finalized），因为 `getBlock` 只接受 slot；被跳过的 slot 记为
  `skipped:<slot>` 且不产生事件，游标可正常前进；`-32004`（区块暂不可用）不算跳过，抛
  `SOL_BLOCK_UNAVAILABLE` 让扫描器重试。
- SOL 交易解析拆成两层：`SolTransactionParser` 解析顶层 + `innerInstructions` 里的 System / Token /
  Token-2022 转账（回答「执行了什么」），`SolTokenBalanceParser` 对 pre/post 余额取并集（回答「账户变了多少」）。
  事件按「指令优先、余额兜底」组装：找不到对应指令的正向余额变化只记收款方，**不按金额相等猜测付款方**。
- SOL 失败交易（`meta.err != null`）整笔跳过，不产生任何转账事实；账户关闭只产生负向变化，不伪造收款。
- SOL 的最终性直接映射 `processed / confirmed / finalized`（`TxStatus.finality`），confirmations 保留节点原值，
  不再用 slot 差值模拟；余额接口统一使用 `finalized` 口径（可入账余额）。
- 未配置的 mint 仍保留事件（`assetCode` 回落为 mint 地址），是否入账由 `chain_asset` 配置决定，不丢链上事实。

### 15.2 重组检测与 UTXO 台账

- 每轮扫描前，用 `chain_scan_checkpoint.last_block_hash` 与节点在**同一高度**的区块哈希比对；不一致即判定重组。
- 只保存了最新区块哈希，无法精确定位分叉点，因此回退 `reorgDepth` 个区块整体重扫（默认 6，`PlatformConfig` 可调）。
- 未入账订单（`DETECTED` / `CONFIRMING` / `CONFIRMED`）置 `ORPHANED`，其事件删除后可被重扫重新入库；
  已入账订单转 `NEEDS_RECONCILIATION`，并**保留其事件**——重扫时 `(chain, tx_hash, event_index, asset)`
  唯一键会拦住重复入库，账本不会被自动冲正。
- BTC 的 `UTXO_CREATE` / `UTXO_SPEND` 同步写穿 `wallet_utxo`：仅平台钱包地址入库，SPEND 标记 `SPENT`；
  UTXO 处于 `LOCKED`（正在签名）时被链上花费，只告警不改状态，留给人工核对。
- UTXO 确认数不再使用入库快照，而是按「当前高度 − 产生高度 + 1」实时计算。
- 重组回滚会作废产生高度在分叉点之后的 UTXO；`scantxoutset` 保留为余额核对工具，不再是选币来源。

### 15.3 配置

```yaml
custody:
  role: scanner            # scanner | broadcaster | outbox | api（demo 仅适用于 mock 模式）
  node:
    mode: remote
    timeout-ms: 5000
    retries: 2
    btc-balance-source: scantxoutset
    endpoints:
      BTC:
        url: http://127.0.0.1:8332
        user: ${BTC_RPC_USER}
        password: ${BTC_RPC_PASSWORD}
      ETH:
        url: https://eth-mainnet.example.com/v1/${ETH_API_KEY}
      SOL:
        url: https://solana-mainnet.example.com
        api-key: ${SOL_API_KEY}
        api-key-header: X-API-KEY
    tokens:
      "0xdAC17F958D2ee523a2206206994597C13D831ec7": USDT
      "EPjFWdd5AufqSSqeM2qN1xzybapC8G4wEGGkZwyTDt1v": USDC
```

| 配置项 | 说明 |
| --- | --- |
| `custody.node.mode` | `mock`（默认）或 `remote`；`remote` 时三条链都必须配 `url`，缺一个启动即失败 |
| `custody.node.timeout-ms` / `retries` | 连接/读超时与网络级重试次数（指数退避，仅对网络错误与 HTTP 5xx 生效） |
| `custody.node.btc-balance-source` | `scantxoutset` 不需要 Core 钱包；`listunspent` 需要钱包已导入 watch-only 地址 |
| `endpoints.<CHAIN>.user/password` | Basic Auth（Bitcoin Core 的 `rpcauth`） |
| `endpoints.<CHAIN>.api-key` | 托管节点 API Key；`api-key-header: Authorization` 时自动加 `Bearer ` 前缀 |
| `custody.node.tokens` | 合约 / mint 到资产编码的映射，必须与 `chain_asset` 配置一致 |

### 15.4 启动

```bash
# 扫描器进程（真实节点）
mvn -pl custody-app spring-boot:run \
  -Dspring-boot.run.arguments="--custody.role=scanner --custody.node.mode=remote"

# 广播器 / Outbox 同理，改 --custody.role 即可
```

### 15.5 失败语义（与 mock 一致）

| 场景 | 节点表现 | 平台行为 |
| --- | --- | --- |
| 网络超时 / 连接失败 / HTTP 5xx | 无响应 | 按 `retries` 退避重试；仍失败则抛 `RPC_UNAVAILABLE`，广播器保持 `PENDING`，不判失败 |
| 节点明确拒绝（手续费过低、余额不足、nonce 冲突） | JSON-RPC `error` | 抛 `JsonRpcException`，**不重试**；广播器记录 `broadcast_attempt` |
| BTC 未确认 / EVM receipt 未生成 / SOL `processed` | 无区块 | 返回 0 确认（`found=true`），继续轮询 |
| 节点不认识该交易 | BTC `-5`；SOL `value=[null]` | 返回 `found=false`、确认数 -1，不判失败 |
| BTC `-5` 且提示 `-txindex` / `provide a block hash` | 节点未建交易索引 | 抛 `NODE_NOT_INDEXED`，广播器保持 `BROADCAST` 并告警，不再当成「交易不存在」 |
| EVM `status=0x0` / SOL `err!=null` | 已上链但执行失败 | `TxStatus.reverted=true`，广播器把 `chain_tx` 置 `FAILED` 并告警 |
| SOL slot 被跳过 | `getBlock` 返回 `-32007` | 视为空块，游标前进，不产生事件 |
| SOL 区块暂不可用 | `getBlock` 返回 `-32004` | 抛 `SOL_BLOCK_UNAVAILABLE`，游标不前进，下一轮重试 |
| SOL `finalized` | `confirmationStatus=finalized` | `Finality=FINALIZED`，广播器直接判定完成，不再看确认数 |
| SOL `processed` / `confirmed` | `confirmations` 可能为 0 | 映射 `PROCESSED` / `CONFIRMED`，继续等待，不提前放行 |
| BTC 重组（游标区块哈希变化） | 同高度哈希不同 | 回退 `reorgDepth` 重扫；未入账 `ORPHANED`，已入账 `NEEDS_RECONCILIATION` |

### 15.6 凭证与运维要求

- 节点只持有**只读 + 广播**凭证，平台任何代码都不会向节点写入私钥、助记词或 Core 钱包密钥。
- Bitcoin Core 需开启 `txindex=1`（`getrawtransaction` 查任意交易）、配置 `rpcauth`，生产建议只读账号 +
  独立的广播账号，并用防火墙限制来源 IP。
- `getblock verbosity=3` 需要 Core 25+；低版本会自动回退 `verbosity=2`，此时 SPEND 事件只有 outpoint
  （金额记 0、来源留空），UTXO 台账仍按 outpoint 正确消费。
- EVM 节点需支持 `eth_getLogs` 的区块区间过滤；托管节点若限制区块范围，需把扫描窗口控制在允许区间内。
- 真实节点模式下不要使用 `demo` 角色（它依赖本地出块），`mine` / `submitDeposit` 会抛 `NODE_NOT_MOCK`。

### 15.7 真实节点连通性验证

```bash
BTC_RPC_URL=http://127.0.0.1:8332 BTC_RPC_USER=rpcuser BTC_RPC_PASSWORD=rpcpass \
ETH_RPC_URL=http://127.0.0.1:8545 \
SOL_RPC_URL=http://127.0.0.1:8899 \
mvn -pl custody-chains test -Dtest=RemoteNodeIntegrationTest
```

三个用例只查询链高度，不广播任何交易，可安全指向测试网；未设置对应环境变量时自动跳过。