# **CEX 充值、提币与钱包安全架构设计**

这个系统建议按照**交易所级别的数字资产托管与资金管理系统**来设计，而不是简单地实现几个区块链 RPC 接口。

核心目标是：

1. 支持 BTC、ETH、SOL 原生资产及稳定币充值、提币。
2. 支持用户充值地址分配、链上交易监听、确认、入账。
3. 支持充值资金自动归集，从用户充值地址归集到平台钱包。
4. 建立热钱包、温钱包、冷钱包三级资产管理体系。
5. 建立独立的密钥管理、交易签名、交易广播体系。
6. 确保资产安全、账本一致性、交易幂等性、异常可恢复性。
7. 支持 7×24 小时运行，并具备后续扩展至亿级用户的能力。

我建议采用以下设计原则：

- **业务系统不持有私钥。**
- **签名系统与业务系统隔离。**
- **钱包地址与私钥分离管理。**
- **链上交易与内部账本分离。**
- **充值、归集、提币均通过统一的链上交易生命周期管理。**
- **热、温、冷钱包之间建立明确的资金流转和审批机制。**

# **一、整体架构**

## **1.1 系统架构图**

## **CEX Digital Asset Custody**

**业务接入层**

充值 API · 提币 API · 用户资产 API · 管理后台

**业务核心层**

Deposit Service

Withdrawal Service

Address Management

Consolidation Service

Transaction Orchestrator

Risk & Compliance

**区块链接入层**

BTC Adapter

EVM Adapter

SOL Adapter

节点 RPC · 区块扫描 · 交易解析 · 广播 · 确认跟踪

**安全托管层**

HSM / MPC

Policy Engine

Key Management

Signing Service

**钱包资产层**

## **热钱包**

在线支付

## **温钱包**

运营调度

## **冷钱包**

长期储备

**内部资金账本 Ledger**

用户资产 · 平台资产 · 冻结资产 · 归集在途 · 提币在途

这里有一个重要的架构边界：

**钱包系统负责链上资产，Ledger 负责交易所内部资产权益。**

两者不能混为一谈。

例如，用户向 BTC 充值地址转入 1 BTC：

- 链上：充值地址收到 1 BTC。
- 充值系统：识别交易并等待确认。
- Ledger：确认达到入账条件后，给用户增加 1 BTC 可用余额。
- 归集系统：把充值地址中的 BTC 转移到平台归集钱包。
- Ledger：不因为归集再次增加用户余额。

归集是平台钱包之间的资产迁移，不是用户的第二次入账。

# **二、区块链及资产模型**

## **2.1 支持的链与资产**

建议将 Chain、Asset、Token 三个概念独立建模。

| 网络       | 原生资产 | 稳定币示例     | 主要特点                |
| -------- | ---- | --------- | ------------------- |
| Bitcoin  | BTC  | —         | UTXO 模型             |
| Ethereum | ETH  | USDT、USDC | Account 模型          |
| Solana   | SOL  | USDT、USDC | Account + SPL Token |

注意：稳定币不是一种独立网络。

例如：

- ETH 网络上的 USDT 是 ERC-20 Token。
- SOL 网络上的 USDT 是 SPL Token。
- BTC 网络上的原生 BTC 采用 UTXO。

后续如果扩展 TRON、BSC、Arbitrum、Optimism 等网络，不应该重构核心充值提币业务。

## **2.2 统一资产定义**

建议使用以下模型：

```plaintext
Blockchain
  ├── BTC
  ├── ETH
  └── SOL

Asset
  ├── BTC
  ├── ETH
  ├── SOL
  ├── USDT
  └── USDC

Token
  ├── ETH: Native ETH
  ├── ETH: USDT (ERC20)
  ├── ETH: USDC (ERC20)
  ├── SOL: Native SOL
  ├── SOL: USDT (SPL)
  └── SOL: USDC (SPL)
```

资产唯一标识建议：

```plaintext
chain_id + asset_type + contract_address
```

原生资产没有合约地址，可以使用固定标识 `NATIVE`。

资产精度使用链上原始整数单位存储，禁止使用浮点数。

# **三、钱包体系设计**

这是整个系统最重要的设计之一。

## **3.1 热钱包、温钱包、冷钱包**

[Udun钱包系统深度解析：不止是钱包，更是企业级加密资产的“保险柜”\_优盾钱包-CSDN博客](https://images.openai.com/static-rsc-4/2cvc8GXpMN7HFCCS7_a-WJi-1GHlijGjeveBZWGuJ2TZQTW-YF_g1Avp3Yrxs1LwA1tVlRxrTCUcODKwg41btm9PX8f0w1w0N82dW6YYiSMlVjoKGW5E_vIZDf--dfjI0iwoBUA01R9oBTr8sjH3Z9NVmduJZnSleL89XEUhlRg?purpose=inline)

**热钱包 Hot Wallet**

高可用在线钱包

承担日常提币和链上资金支出，在线签名，严格限额。

- 资金规模：满足日常流动性。
- 签名：在线 MPC/HSM。
- 风控：单笔、单日、地址白名单、余额阈值。

[Cobo Custodial Wallets](https://images.openai.com/static-rsc-4/55T-7WM5GVLNOFAxPgFoh6wBDipJG7Wb7wtsqgLgAjgpVFCwaZ8_UqHpeRrhCz12kS5eM7dv1ekf34JwgTr7o9h1UvewzlkZAndc59O370X8_K2_eCR2LfGO93Tqc_dCr9rrmoA9DNigymeoFpxmzHSiFvXCOxR6g6ae_J6RXBM?purpose=inline)

**温钱包 Warm Wallet**

受控运营钱包

承担热钱包补充、归集资金中转及运营调度。

- 资金规模：中等规模。
- 签名：隔离签名环境。
- 风控：审批、限额、延迟执行。

[Crypto Custody in 2026: How Investors Actually Store Digital Assets Safely February, 2026 | Cryptowisser](https://images.openai.com/static-rsc-4/HWb53bUGEgxYgjRXGZbiLLbjgcIxDHo6rPWTilJFGl4aXvsw118W0uUqZ5KzQwpn1_BbKoDfOCT8AqFOoEF5jFJcTA-Qi2uEL0b_wLRMSp6HfZgV9IJ0U0pn854RYfBloNI1DUSqeAADriIRytweKAz1pf5rkRV02bCbNFAEv2g?purpose=inline)

**冷钱包 Cold Wallet**

离线储备

承担长期资产储备，不参与日常自动化交易。

- 资金规模：大部分平台储备资产。
- 签名：离线 MPC 或离线 HSM。
- 风控：多人审批、物理隔离、人工操作。

需要特别强调：

热、温、冷钱包是资产运营和安全等级的划分，不是简单的三个数据库表。

每一级钱包都应该有自己的：

- 地址体系。
- 密钥体系。
- 签名策略。
- 交易审批策略。
- 资产余额管理。
- 风险控制策略。

## **3.2 推荐钱包地址规划**

以 ETH 为例：

```plaintext
ETH Network
│
├── Deposit Wallets
│   ├── User A Deposit Address
│   ├── User B Deposit Address
│   └── User C Deposit Address
│
├── Hot Wallet
│   └── ETH Hot Address
│
├── Warm Wallet
│   └── ETH Warm Address
│
└── Cold Wallet
    └── ETH Cold Address
```

对于 BTC：

```plaintext
BTC Network
│
├── User Deposit Addresses
├── Hot Wallet (UTXO)
├── Warm Wallet (UTXO)
└── Cold Wallet (UTXO)
```

对于 SOL：

```plaintext
Solana
│
├── User Deposit Addresses
│   ├── SOL Address
│   └── SPL Token Accounts
├── Hot Wallet
├── Warm Wallet
└── Cold Wallet
```

这里有一个重要区别：

BTC 采用 UTXO 模型，需要考虑 UTXO 选择、找零、手续费及 UTXO 碎片化。

ETH 和 SOL 采用账户模型，需要考虑账户余额、Nonce 或交易 Blockhash、Token Account 等问题。

因此，不能用同一种底层交易构建逻辑处理所有链。

# **四、充值系统设计（Deposit）**

充值系统的核心职责是：

1. 为用户生成或分配充值地址。
2. 监听链上交易。
3. 识别原生资产和 Token 转账。
4. 处理区块确认数。
5. 处理链重组。
6. 充值成功后更新 Ledger。
7. 触发自动归集。

## **4.1 充值地址分配**

推荐采用 HD Wallet（分层确定性钱包）+ 地址派生模式。

以 BTC、ETH、SOL 为例：

```plaintext
Master Key / Account
       |
       | HD Derivation
       |
       +---- BTC Deposit Account
       |        |
       |        +---- User A Address
       |        +---- User B Address
       |        +---- User C Address
       |
       +---- ETH Deposit Account
       |        |
       |        +---- User A Address
       |        +---- User B Address
       |        +---- User C Address
       |
       +---- SOL Deposit Account
                |
                +---- User A Address
                +---- User B Address
                +---- User C Address
```

建议：

- 每个用户、每条链分配独立充值地址。
- ETH 的原生 ETH、ERC-20 Token 可以共用一个充值地址。
- SOL 的原生 SOL、SPL Token 可以共用一个钱包地址，但需要正确处理 Token Account。
- BTC 为每个用户分配独立的收款地址。
- 私钥由 MPC/HSM 托管，地址派生服务不直接接触私钥。

注意：HD Wallet 的 xpub 可以用于非敏感环境中的地址派生，但 xpub 本身仍然属于敏感基础设施数据。应做好访问控制、加密和审计。

对于 SOL，需要额外考虑 ATA（Associated Token Account）的创建与管理。不能将 SOL 的 Token Account 和钱包主地址简单视为同一个账户。

## **4.2 充值数据流**

## **Deposit Lifecycle**

1. **用户获取充值地址**

   Address Service 分配地址，绑定 userId、chainId、assetId。
2. **区块链监听**

   Blockchain Scanner 监听新区块、交易及 Token Transfer。
3. **交易识别**

   根据充值地址、交易哈希、资产类型解析充值记录。
4. **等待确认**

   达到币种配置的确认要求，处理区块重组。
5. **充值风控**

   检查最小充值额、黑名单、异常交易、资产类型。
6. **更新 Ledger**

   原子化生成充值业务单据及账本分录，增加用户资产。
7. **触发自动归集**

   根据归集策略将资金转移至热钱包或温钱包。

## **4.3 不同链的监听方式**

| 链   | 监听方式                      | 关键处理                               |
| --- | ------------------------- | ---------------------------------- |
| BTC | Block Scanner / ZMQ / RPC | UTXO、交易确认、区块重组                     |
| ETH | Block Scanner / Logs      | Native Transfer、ERC-20 Transfer    |
| SOL | RPC / WebSocket / Indexer | Native Transfer、SPL Token Transfer |

建议采用：

**主动区块扫描为主，WebSocket 为辅。**

WebSocket 用于降低事件发现延迟，但不能作为唯一数据来源，因为连接中断、节点重启、消息丢失都可能造成漏单。

扫描系统应持久化区块高度和扫描游标。

例如：

```plaintext
chain_scan_checkpoint

chain_id
latest_scanned_height
latest_confirmed_height
latest_finalized_height
updated_at
```

扫描过程必须支持：

- 重复扫描。
- 断点续扫。
- 区块回滚。
- 多节点交叉验证。
- 历史区块补扫。

## **4.4 充值确认策略**

不能所有链都使用固定确认数。

建议配置化：

| 网络  | 确认策略                  | 说明               |
| --- | --------------------- | ---------------- |
| BTC | N 个区块确认               | 根据资产风险和充值金额调整    |
| ETH | Finalized 优先          | 区分安全确认与最终性       |
| SOL | Confirmed / Finalized | 大额充值优先 Finalized |

这里建议区分三个状态：

```plaintext
DETECTED
    ↓
CONFIRMING
    ↓
CONFIRMED
    ↓
CREDITED
```

其中：

- DETECTED：发现交易。
- CONFIRMING：正在等待确认。
- CONFIRMED：达到平台确认策略。
- CREDITED：已经完成内部账本入账。

ETH、SOL 等链需要结合链的最终性机制设计确认策略，而不只是简单统计区块数。

**尤其重要：入账状态和区块扫描状态必须分离。**

否则，发生链重组时，可能导致已经入账的资产无法正确处理。

## **4.5 充值幂等性**

建议使用以下唯一键：

```plaintext
chain_id
+ tx_hash
+ event_index
+ asset_id
```

其中：

- BTC：event_index 可对应输出索引 vout。
- ETH：原生转账可按交易及转账事件区分，ERC-20 使用 Log Index。
- SOL：需要结合交易签名、指令及转账事件索引识别。

不要简单使用 tx_hash 作为充值唯一键，因为一笔交易可能包含多个资产转账事件。

充值入账需要满足：

```plaintext
Deposit Order
      |
      v
Ledger Transaction
      |
      v
Ledger Entries
      |
      v
Account Balance
```

充值订单与 Ledger Transaction 建议在同一个数据库事务中完成，或者通过可靠 Outbox 实现事务外的异步处理。

同一充值事件无论扫描多少次，只能入账一次。

# **五、自动归集系统（Consolidation）**

这是充值体系中容易被低估的模块。

充值地址承担收款职责，但通常不应该长期保留大量资产。

需要把分散在用户充值地址中的资产自动归集到平台统一钱包。

## **5.1 归集整体流程**

## **Deposit Consolidation**

**用户充值地址**

User A / User B / User C

余额检查 · 最小归集额 · 手续费检查

**归集任务 Consolidation Job**

调度 · 风控 · 交易构建 · 签名

**热钱包**

日常流动性

**温钱包**

集中运营资金

资金超额时再进行储备调拨

**冷钱包**

长期储备资产

我建议：

- 用户充值地址 → 温钱包：常规归集。
- 温钱包 → 热钱包：补充日常流动性。
- 热钱包 → 温钱包：超过热钱包储备上限时转出。
- 温钱包 → 冷钱包：超过温钱包储备上限时转出。
- 冷钱包 → 温钱包：需要补充资金时，走严格人工审批流程。

为什么建议充值先归集到温钱包，而不是全部直接归集到热钱包？

因为充值是外部资金流入，而热钱包承担高频对外支出。如果所有充值都直接流入热钱包，会增加热钱包的资产暴露面。

不过也可以根据业务规模，配置部分小额、高频充值直接归集到热钱包。

## **5.2 归集策略**

建议建立独立的归集策略：

| 策略     | 说明                        |
| ------ | ------------------------- |
| 最小归集金额 | 余额达到阈值后触发                 |
| 定时归集   | 每隔一定时间检查                  |
| 余额触发   | 超过充值地址余额阈值                |
| 手续费触发  | Gas / BTC UTXO 手续费满足要求后执行 |
| 大额优先   | 大额资金优先归集                  |
| 风险触发   | 风险地址、异常充值单独处理             |

归集不能只考虑充值金额，还要考虑手续费。

例如：

ETH 用户地址有 100 USDT，但没有 ETH，那么无法直接发起 ERC-20 转账。

需要先向该地址补充 ETH Gas。

因此，ETH Token 归集需要：

```plaintext
USDT Deposit Address
       |
       | Check USDT Balance
       |
       v
Check ETH Gas Balance
       |
       | Insufficient
       |
       v
Gas Funding
       |
       v
USDT Consolidation
       |
       v
Warm Wallet
```

这里的 Gas Funding 本身也是一笔链上交易，必须纳入独立的资金管理、风险控制和交易追踪。

更进一步，可以研究 ERC-4337 或专门的代付方案，但不建议在第一版就把所有充值地址改造成智能合约账户。

## **5.3 BTC 归集的特殊处理**

BTC 不需要像 ETH ERC-20 那样逐地址补充 Gas，但要解决 UTXO 问题。

例如：

```plaintext
Address A: UTXO 0.1 BTC
Address B: UTXO 0.2 BTC
Address C: UTXO 0.3 BTC
```

归集时需要：

1. 获取所有可用 UTXO。
2. 过滤已花费、已锁定及风险 UTXO。
3. 选择 UTXO。
4. 构建交易。
5. 计算矿工手续费。
6. 生成找零输出。
7. 签名。
8. 广播。
9. 跟踪确认。

建议设计独立 UTXO 管理模块，维护：

```plaintext
AVAILABLE
LOCKED
PENDING_SPEND
SPENT
```

特别要注意：UTXO 选取与锁定必须具有并发控制，否则两个归集任务可能同时花费同一个 UTXO。

## **5.4 SOL 归集的特殊处理**

SOL 归集需要分别考虑：

- SOL 原生余额。
- SPL Token 余额。
- Token Account。
- 账户租金要求。
- 交易费用。
- Blockhash 过期。

特别是 SPL Token 归集，需要保证源地址具备足够 SOL 支付交易手续费。

此外，多个用户地址可以归集到统一的 Token Account，但需要维护账户创建、关闭和租金返还等生命周期。

## **5.5 归集任务状态机**

建议：

```plaintext
CREATED
   |
   v
CHECKING_BALANCE
   |
   v
CHECKING_FEE
   |
   +----> WAITING_GAS
   |
   v
READY_TO_SIGN
   |
   v
SIGNING
   |
   v
BROADCASTING
   |
   v
PENDING_CONFIRMATION
   |
   v
SUCCESS
```

异常状态：

```plaintext
FAILED
REJECTED
EXPIRED
NEEDS_RECONCILIATION
```

需要注意：

**广播超时不等于交易失败。**

比如 ETH 广播超时，可能节点已经接受了交易，只是响应丢失。

此时应该根据交易哈希、Nonce、节点交易池及链上状态进行查询，不能直接重新构建一笔交易，否则可能造成重复支付。

# **六、提币系统设计（Withdrawal）**

提币是安全风险最高的业务之一。

我建议提币设计为：

**用户请求 → 风控 → 冻结资产 → 交易审核 → 构建交易 → 签名 → 广播 → 链上确认 → 完成账务处理。**

## **6.1 提币完整流程**

## **Withdrawal Lifecycle**

1. 用户提交提币申请，校验地址、网络、金额。
2. 风控系统检查账户、设备、IP、地址风险、提币额度。
3. Ledger 冻结用户资产。
4. 交易审批，根据金额和风险等级决定自动或人工审核。
5. 选择热钱包，检查余额、Nonce / UTXO / Gas。
6. 构建未签名交易，执行交易策略检查。
7. Signing Service 独立签名。
8. 广播交易，记录交易哈希。
9. 监听链上确认，完成提币账务处理。

## **6.2 提币账务设计**

假设用户提取 100 USDT，手续费 1 USDT。

提交提币时：

```plaintext
用户可用余额       -101 USDT
用户冻结余额       +101 USDT
```

提币成功后：

```plaintext
用户冻结余额       -101 USDT
平台提币清算账户   +101 USDT
```

这里的平台提币清算账户代表已完成用户资产扣减、等待链上资金成本和手续费结算的内部核算过程，实际科目应根据手续费归属和财务规则拆分。

假设实际链上支出为 100 USDT，手续费为 1 USDT，平台收取 1 USDT：

```plaintext
链上支出            100 USDT
平台手续费收入        1 USDT
用户总扣款          101 USDT
```

如果提币失败：

```plaintext
用户冻结余额       -101 USDT
用户可用余额       +101 USDT
```

如果已经广播，不能因为暂时查不到交易就直接释放冻结资金。

必须先确定交易没有成功上链，也不存在有效的待处理交易。

## **6.3 提币状态机**

建议把业务订单状态和链上交易状态拆开。

业务订单：

```plaintext
CREATED
RISK_CHECKING
FROZEN
APPROVING
APPROVED
PROCESSING
COMPLETED
REJECTED
FAILED
```

链上交易：

```plaintext
UNSIGNED
SIGNED
BROADCASTING
PENDING
CONFIRMED
FINALIZED
REPLACED
DROPPED
FAILED
```

为什么拆开？

因为一次提币可能对应多次链上交易。

例如 ETH 交易因为 Gas 价格过低，可能需要使用相同 Nonce 替换交易。

这时候：

- 提币业务订单仍然是同一笔。
- 链上交易可能有多个 Hash。
- 最终只应该有一笔交易产生有效资金支出。

建议采用：

```plaintext
Withdrawal Order 1:N Chain Transactions
```

## **6.4 提币热钱包资金不足**

建议建立热钱包余额监控：

```plaintext
Hot Wallet Balance
       |
       v
Check Minimum Balance
       |
       +---- Sufficient ---> Withdrawal
       |
       +---- Insufficient
                    |
                    v
             Warm Wallet Transfer
                    |
                    v
             Hot Wallet Refill
                    |
                    v
                Withdrawal
```

温钱包补充热钱包也必须经过独立的交易审批与签名策略，不能因为是内部调拨就绕过安全校验。

# **七、签名系统安全设计（重点）**

这是我认为整个系统最值得投入架构资源的地方。

首先明确三个不同概念：

1. 密钥管理：私钥如何产生、保存、备份、恢复。
2. 签名服务：谁可以使用密钥签名、签什么交易。
3. 交易广播：谁可以把签名后的交易发送到区块链。

这三个职责必须分离。

## **7.1 推荐签名架构**

## **Isolated Signing Architecture**

**业务服务**

Deposit / Withdrawal / Consolidation

**Transaction Policy Engine**

交易验证、限额、白名单、审批、风险检测

**Signing Gateway**

身份认证、授权验证、签名请求管理

**MPC Cluster**

分布式密钥分片

**HSM**

硬件密钥保护

**Signed Transaction**

只输出签名结果，不暴露私钥

**Broadcast Service**

独立节点广播、交易追踪

## **7.2 MPC 与 HSM 如何选择？**

| 方案    | 优势                | 劣势               | 推荐用途      |
| ----- | ----------------- | ---------------- | --------- |
| HSM   | 硬件隔离、成熟、性能稳定      | 设备及部署成本较高，集群管理复杂 | 密钥保护、签名   |
| MPC   | 私钥不在单点完整出现，可分布式授权 | 协议复杂，运维和恢复要求高    | 热钱包、温钱包   |
| 软件私钥  | 实现简单、开发成本低        | 私钥泄露风险极高         | 不建议生产环境使用 |
| 离线冷签名 | 在线攻击面小            | 操作效率低            | 冷钱包       |

我的建议是：

- 热钱包：MPC 优先，或采用具备严格隔离和策略控制的 HSM。
- 温钱包：MPC + 多方审批，或独立 HSM 集群。
- 冷钱包：离线 MPC / 离线 HSM，配合多方授权和离线签名流程。

MPC 并不天然意味着安全。密钥分片、参与方独立性、通信安全、协议实现、恢复流程都需要经过严格审计。

如果使用第三方 MPC 托管服务，也需要评估供应商是否能够单方面控制资产。

## **7.3 私钥生命周期管理**

建议建立完整的密钥生命周期：

```plaintext
KEY_GENERATION
      |
      v
KEY_DISTRIBUTION
      |
      v
KEY_BACKUP
      |
      v
KEY_ACTIVATION
      |
      v
KEY_ROTATION
      |
      v
KEY_RECOVERY
      |
      v
KEY_DESTRUCTION
```

关键要求：

- 私钥生成必须在安全环境内完成。
- 禁止私钥明文写入数据库。
- 禁止私钥明文写入日志。
- 禁止业务服务读取私钥。
- 密钥分片必须分开存储。
- 备份需要独立安全域。
- 密钥恢复需要多人授权。
- 密钥操作必须全程审计。
- 密钥轮换需要考虑已有地址和资产迁移。

需要注意，密钥轮换不一定意味着地址发生变化。对于传统 HD Wallet，父级密钥轮换、派生路径变化与已有地址的控制权迁移是不同问题，不能简单地把轮换当作重新生成一个密钥。

## **7.4 签名前的交易安全校验**

这里我建议设计一个独立的 Transaction Policy Engine。

签名服务不能只检查调用方是否有权限，而应该检查交易本身。

例如：

```plaintext
Transaction Request
       |
       v
Verify Caller Identity
       |
       v
Verify Wallet Permission
       |
       v
Verify Chain ID
       |
       v
Verify Asset
       |
       v
Verify From Address
       |
       v
Verify To Address
       |
       v
Verify Amount
       |
       v
Verify Nonce / UTXO
       |
       v
Verify Fee
       |
       v
Verify Contract / Method
       |
       v
Verify Approval
       |
       v
Sign
```

尤其需要防范以下风险：

| 风险       | 防护措施                 |
| -------- | -------------------- |
| 签名接口被滥用  | 强身份认证、服务间 mTLS、细粒度授权 |
| 提币地址被篡改  | 签名前独立校验目的地址          |
| 金额被篡改    | 交易内容与业务订单绑定          |
| 恶意合约调用   | 合约地址及方法白名单           |
| 无限授权     | ERC-20 Approve 严格限制  |
| 重复签名     | Sign Request ID 幂等   |
| Nonce 冲突 | 独立 Nonce 管理          |
| 私钥泄露     | MPC/HSM、隔离网络         |
| 内部人员作恶   | 职责分离、双人或多人审批         |
| 恶意升级     | 变更审批、代码审计、签名策略版本控制   |

**一个很关键的设计：签名服务应该能够独立解析和验证交易，而不是盲目信任业务服务传过来的交易数据。**

例如 ETH 的交易签名服务需要验证：

- chainId。
- nonce。
- to。
- value。
- gasLimit。
- maxFeePerGas。
- maxPriorityFeePerGas。
- calldata。
- Token 合约地址。
- Token 转账接收地址和数量。

ERC-20 的 `transfer` 和 `approve` 必须区别对待。

对 SOL，则需要解析交易中的账户、Program ID、指令和 Token 转账目标；对 BTC，需要校验每个输入 UTXO、输出地址、输出金额和找零地址。

签名服务最好使用独立的链解析库，并对解析器版本进行严格管理。

## **7.5 签名请求与审批绑定**

建议每一笔签名请求都生成不可变的交易摘要：

```plaintext
sign_request_id
wallet_id
chain_id
from_address
to_address
asset_id
amount
fee_limit
transaction_hash
business_order_id
policy_version
approval_id
expires_at
```

签名时重新计算交易摘要，并与已经审批的摘要比对。

不能出现：

```plaintext
审批：转账 100 USDT 到地址 A

签名：转账 1000 USDT 到地址 B
```

这类审批与签名内容不一致的问题。

还可以使用审批有效期、交易摘要哈希、一次性授权 Token，防止签名请求重放。

# **八、钱包安全与资产安全体系**

签名安全只是其中一部分。钱包本身还需要考虑网络、主机、权限、运营和资产分布风险。

## **8.1 网络隔离**

建议按照安全等级划分网络区域：

| 区域    | 允许访问         | 禁止访问       |
| ----- | ------------ | ---------- |
| 业务网络  | 业务数据库、内部服务   | 直接访问私钥     |
| 链接入网络 | 区块链节点、广播服务   | 访问签名密钥     |
| 签名网络  | 签名网关、MPC/HSM | 公网及普通业务数据库 |
| 冷钱包区域 | 离线签名设备       | 互联网和业务网络   |

尤其是冷钱包，建议真正采用物理或强逻辑隔离，不应该只是部署在另一台云服务器上。

## **8.2 热钱包资产限额**

热钱包不应该存放全部平台资产。

建议设置：

```plaintext
Hot Wallet
  ├── Maximum Balance
  ├── Minimum Balance
  ├── Single Transaction Limit
  ├── Daily Withdrawal Limit
  ├── Hourly Withdrawal Limit
  └── Emergency Freeze Threshold
```

具体数值应该根据：

- 平台每日提币量。
- 提币高峰。
- 资产波动。
- 链上手续费。
- 补充资金所需时间。
- 应急恢复能力。

进行测算。

## **8.3 多人审批机制**

建议建立金额和风险等级审批体系。

例如：

| 业务场景    | 审批方式        |
| ------- | ----------- |
| 小额日常提币  | 自动审批        |
| 中额提币    | 风控自动 + 策略授权 |
| 大额提币    | 双人或多人审批     |
| 热钱包补充   | 独立资金调度审批    |
| 温钱包转冷钱包 | 多人审批        |
| 冷钱包转出   | 离线多人审批      |
| 修改提币白名单 | 强认证 + 冷静期   |
| 签名策略变更  | 双人复核 + 安全审计 |

这里要区分业务审批和密码学签名门限：

- 业务审批：决定是否允许这笔交易。
- MPC 门限：决定是否具备完成密码学签名的参与方授权。

两者不能相互替代。

## **8.4 紧急熔断**

需要设计全局以及单链级别的 Emergency Freeze。

触发条件可以包括：

- 热钱包资产异常减少。
- 签名请求数量异常。
- 异常提币集中出现。
- 链上节点数据异常。
- MPC 节点异常。
- 私钥或密钥分片泄露。
- 发现恶意内部人员操作。

熔断之后：

```plaintext
停止新提币
停止自动归集
停止热钱包补充
暂停高风险签名
保留链上扫描
保留资产监控
保留审计和告警
```

注意，不应一刀切关闭所有系统。尤其要保留链上监听和资产核查能力。

# **九、数据库核心模型设计**

我建议将数据库拆分为业务域、钱包域、交易域、签名域和账本域。

以下是第一版核心表设计建议。

## **9.1 资产配置**

**blockchain_network**

```plaintext
id
chain_code
chain_name
network_type
chain_id
native_asset_id
confirm_policy
finality_policy
status
created_at
updated_at
```

**asset**

```plaintext
id
asset_code
asset_name
asset_type
decimals
status
created_at
updated_at
```

**chain_asset**

```plaintext
id
chain_id
asset_id
contract_address
token_standard
is_native
min_deposit_amount
min_withdraw_amount
deposit_enabled
withdraw_enabled
created_at
updated_at
```

这里的 `chain_asset` 用于描述同一资产在不同网络中的发行和映射关系。

例如 ETH-ERC20 USDT 与 SOL-SPL USDT 属于同一个业务资产 USDT，但属于不同的链上资产实例。

## **9.2 钱包管理**

**wallet**

```plaintext
id
wallet_name
wallet_type
chain_id
security_level
key_id
derivation_path
wallet_status
created_at
updated_at
```

wallet_type：

```plaintext
DEPOSIT
HOT
WARM
COLD
```

**wallet_address**

```plaintext
id
wallet_id
user_id
chain_id
address
address_index
address_type
asset_id
address_status
created_at
updated_at
```

注意：

同一个 ETH 地址可能同时支持 ETH、USDT、USDC，不应该强制每种资产生成一个地址。

因此实际设计时，可以将地址和链的关系独立建模，再通过地址支持资产配置关联。

## **9.3 充值管理**

**deposit_order**

```plaintext
id
user_id
chain_id
asset_id
tx_hash
event_index
from_address
to_address
amount
block_height
block_hash
confirmations
deposit_status
credited_at
created_at
updated_at
```

唯一约束：

```plaintext
UNIQUE(chain_id, tx_hash, event_index, asset_id)
```

**chain_scan_checkpoint**

```plaintext
id
chain_id
scanner_id
latest_scanned_height
latest_confirmed_height
latest_finalized_height
updated_at
```

**deposit_event**

```plaintext
id
chain_id
block_height
block_hash
tx_hash
event_index
event_type
event_data
processing_status
created_at
```

deposit_event 保存原始链上事件，用于重复处理、异常排查和历史补偿。

## **9.4 归集管理**

**consolidation_order**

```plaintext
id
chain_id
asset_id
source_wallet_id
source_address
target_wallet_id
target_address
amount
fee_amount
tx_hash
consolidation_status
created_at
updated_at
```

**wallet_utxo**

```plaintext
id
wallet_id
tx_hash
output_index
address
amount
utxo_status
locked_by
created_at
updated_at
```

wallet_utxo 主要服务于 BTC。

## **9.5 提币管理**

**withdrawal_order**

```plaintext
id
user_id
chain_id
asset_id
from_wallet_id
to_address
amount
fee_amount
total_amount
risk_status
approval_status
withdrawal_status
ledger_transaction_id
created_at
updated_at
```

**chain_transaction**

```plaintext
id
business_type
business_order_id
chain_id
wallet_id
tx_hash
nonce
raw_transaction
transaction_status
fee_amount
broadcast_at
confirmed_at
created_at
updated_at
```

一个提币订单可以对应多笔链上交易，支持交易替换和重试。

## **9.6 签名管理**

**sign_request**

```plaintext
id
business_type
business_order_id
wallet_id
chain_id
transaction_digest
policy_version
approval_id
sign_status
expires_at
created_at
updated_at
```

**sign_audit_log**

```plaintext
id
sign_request_id
operator_id
operation_type
operation_result
request_digest
policy_result
created_at
```

注意：签名数据库不能保存私钥、MPC 分片或明文敏感密钥。

原始未签名交易、已签名交易等数据也应按敏感级别加密存储，控制访问权限。

# **十、系统一致性与资金核对**

对于 CEX，这部分不能缺失。

链上交易成功不代表内部账本一定成功，内部账本入账也不代表链上资金一定已经归集。

需要建立三层核对机制。

## **10.1 三层核对**

| 核对类型   | 核对内容                    | 目的        |
| ------ | ----------------------- | --------- |
| 充值业务核对 | 链上充值事件 vs Deposit Order | 发现漏单、重复充值 |
| 账务核对   | Deposit Order vs Ledger | 发现多记、少记   |
| 钱包核对   | 链上钱包余额 vs 钱包内部余额        | 发现链上资产差异  |

此外，还需要提币和归集专项核对：

```plaintext
Withdrawal Order
       ↕
Chain Transaction
       ↕
Blockchain

Consolidation Order
       ↕
Chain Transaction
       ↕
Blockchain
```

## **10.2 钱包余额核对**

对于每条链、每种资产，维护：

```plaintext
链上余额
钱包内部余额
已归集余额
归集在途余额
提币在途余额
Gas 余额
```

注意不要把不同状态重复计算。

例如：

```plaintext
用户充值地址链上余额：100 USDT
归集在途：100 USDT
```

此时这 100 USDT 仍然属于充值地址控制下的链上资产，不能再把它计算为温钱包余额。

建议建立资产核算公式：

\\[ 平台链上总资产 = \sum\_{所有受控地址} 链上余额 \\]

而：

\\[ 链上总资产 = 热钱包资产 + 温钱包资产 + 冷钱包资产 + 充值地址资产 + 其他受控地址资产 \\]

这里每个地址只能统计一次。

对于 BTC，需要根据 UTXO 统计未花费资产；对于 ETH 和 SOL，需要分别统计原生资产和 Token 余额。

还要区分链上资产与用户负债：

\\[ 平台净资产 = 平台链上资产 - 用户资产负债 \\]

这个指标不应简单地使用所有钱包余额减去所有用户余额就认为完成财务核算，还需要纳入手续费、平台自有资产、在途资金和其他负债科目。

# **十一、技术实现与高可用架构**

结合你之前研究的交易所核心系统，我建议采用 Java 微服务 + 独立链适配器的架构。

## **11.1 技术选型**

| 模块    | 建议技术                 |
| ----- |----------------------|
| 核心业务  | Java / Spring Boot   |
| 链适配器  | Java / Go / Rust     |
| 业务数据库 | MySQL 5.7.x          |
| 缓存    | Redis                |
| 消息队列  | Kafka                |
| 任务调度  | XXL-JOB / 内部调度       |
| 交易事件  | Kafka + Outbox       |
| 钱包签名  | MPC / HSM            |
| 监控    | Prometheus + Grafana |
| 日志    | ELK / Loki           |
| 链上数据  | 自建节点 + 第三方节点冗余       |

我倾向于：

- 充值提币、钱包管理、账务处理使用 Java。
- BTC、ETH、SOL 分别实现独立 Adapter。
- 签名系统独立部署，使用更严格的网络和运行环境。
- 链上节点不依赖单一服务商。

## **11.2 多链 Adapter 设计**

建议定义统一接口：

```java
public interface BlockchainAdapter {

    // 查询区块高度
    long getLatestBlockHeight();

    // 扫描区块
    List<ChainTransaction> scanBlock(long height);

    // 查询交易
    ChainTransaction getTransaction(String txHash);

    // 查询地址余额
    BigInteger getBalance(String address, String assetId);

    // 构建未签名交易
    UnsignedTransaction buildTransaction(
        TransactionRequest request
    );

    // 广播交易
    BroadcastResult broadcast(
        SignedTransaction transaction
    );

    // 查询交易确认状态
    ConfirmationResult getConfirmation(
        String txHash
    );
}
```

实际实现中，不建议强迫三条链完全统一底层数据模型。

可以采用：

```plaintext
BlockchainAdapter
    |
    +---- BitcoinAdapter
    |        +---- UTXO Manager
    |        +---- Bitcoin Transaction Builder
    |
    +---- EthereumAdapter
    |        +---- Nonce Manager
    |        +---- Gas Manager
    |        +---- ERC20 Parser
    |
    +---- SolanaAdapter
             +---- Account Manager
             +---- SPL Token Parser
             +---- Blockhash Manager
```

统一的是业务能力和生命周期，而不是链底层的数据结构。

## **11.3 高可用部署**

建议至少采用以下隔离：

```plaintext
                    Global Gateway
                          |
              +-----------+-----------+
              |                       |
          Region A                 Region B
              |                       |
       Deposit Service          Deposit Service
       Withdrawal Service       Withdrawal Service
              |                       |
       Kafka Cluster             Kafka Cluster
              |                       |
       Blockchain Nodes          Blockchain Nodes

                 Shared Ledger Domain
                         |
                  Wallet Management
                         |
                   Signing Gateway
                         |
                    MPC / HSM
```

对于多区域部署：

- 充值监听可以多区域冗余，但入账必须有唯一处理权。
- 提币订单需要全局唯一幂等标识。
- Nonce 和 UTXO 必须具备强一致的分配和锁定机制。
- 签名请求必须具备全局唯一性。
- 同一钱包不能因为多区域同时运行而出现双重支出。
- Ledger 账务需要明确唯一写入主路径。

尤其是 ETH Nonce 管理，建议采用单钱包逻辑主控或强一致分配服务，不能依赖 Redis 普通自增就认为已经解决并发问题。

## **11.4 关键消息与事务一致性**

推荐使用 Outbox：

```plaintext
Deposit Service
      |
      v
MySQL Transaction
  ├── Insert Deposit Order
  ├── Insert Ledger Transaction
  ├── Insert Ledger Entry
  └── Insert Outbox Event
      |
      v
Commit
      |
      v
Outbox Publisher
      |
      v
Kafka
      |
      v
Consolidation Service
```

需要强调：

- 充值入账必须保证业务订单和 Ledger 的一致性。
- 归集不能阻塞充值入账。
- 归集失败不能影响用户已经完成的充值入账。
- 消息重复投递必须幂等。
- 失败任务必须支持重试、补偿和人工处理。

# **十二、重点风险及防护清单**

我建议把安全设计分成四个层面。

| 层面   | 主要风险           | 核心防护                    |
| ---- | -------------- | ----------------------- |
| 密钥安全 | 私钥、分片泄露        | MPC/HSM、离线备份、权限隔离       |
| 签名安全 | 非授权交易签名        | Policy Engine、交易解析、多人审批 |
| 钱包安全 | 热钱包被盗、内部人员作恶   | 资产限额、网络隔离、熔断            |
| 业务安全 | 重复充值、重复提币、账务错乱 | 幂等、状态机、Ledger 核对        |

还需要额外考虑以下问题：

1. RPC 节点被攻击或返回错误数据。
2. 链发生重组。
3. 广播成功但返回超时。
4. 交易手续费突然上涨。
5. 热钱包 Gas 不足。
6. BTC UTXO 碎片化。
7. SOL Blockhash 过期。
8. 提币地址被内部人员篡改。
9. Token 合约升级、暂停或黑名单机制。
10. 签名系统遭受拒绝服务攻击。
11. MPC 节点部分失效。
12. 冷钱包恢复和灾难恢复失败。

# **十三、推荐的第一版实施范围**

不建议一开始就实现完整的全球化托管体系。可以按照下面的顺序建设。

## **实施路线图**

1. **阶段一：基础钱包与充值**

   P0
    - BTC、ETH、SOL 地址管理。
    - ETH ERC-20、SOL SPL Token。
    - 链上扫描和交易解析。
    - 充值确认与 Ledger 入账。
    - 基础热、温、冷钱包管理。
2. **阶段二：自动归集**

   P0
    - BTC UTXO 管理。
    - ETH Nonce、Gas 管理。
    - SOL Token Account 管理。
    - 归集策略和任务状态机。
    - Gas Funding。
    - 归集核对和异常补偿。
3. **阶段三：提币与签名**

   P0
    - 提币订单。
    - 余额冻结。
    - 提币风控。
    - 交易构建。
    - MPC/HSM 签名。
    - 广播及确认。
    - 多级审批和紧急熔断。
4. **阶段四：机构级资产安全**

   P1
    - 冷钱包离线签名。
    - 多人授权。
    - 多区域灾备。
    - 密钥恢复演练。
    - 多节点交叉验证。
    - 全量资产核对。
5. **阶段五：规模化运营**

   P2
    - 全球多区域节点。
    - 多链扩展。
    - 智能归集。
    - 动态热钱包资金管理。
    - 风险策略自动调整。
    - 资产运营和资金效率优化。

# **十四、我的最终架构建议**

如果让我来负责这套 CEX 钱包系统的架构，我会做以下几个核心决策：

| 架构决策   | 我的选择               | 原因         |
| ------ | ------------------ | ---------- |
| 钱包分层   | 热、温、冷三级            | 降低资产暴露风险   |
| 用户充值地址 | HD 派生独立地址          | 便于识别、隔离和归集 |
| 签名体系   | MPC + HSM          | 降低单点密钥风险   |
| 冷钱包    | 离线签名               | 尽可能减少在线攻击面 |
| 充值扫描   | 自建节点 + 第三方冗余       | 防止单节点数据异常  |
| 充值入账   | 确认策略 + Ledger 原子记账 | 防止重复入账     |
| 自动归集   | 异步任务 + 独立交易生命周期    | 不影响充值主流程   |
| 提币     | 风控 + 冻结 + 审批 + 签名  | 控制资金流出风险   |
| 交易管理   | 业务订单与链上交易分离        | 支持替换、重试和恢复 |
| 账务核对   | 链上、业务、Ledger 三层核对  | 发现资金差异     |

我认为这里最关键的不是钱包地址管理，也不是区块链扫描，而是下面三个系统：

**第一，Transaction Orchestrator。**

统一管理充值、归集、提币的链上交易生命周期，解决交易构建、签名、广播、确认、重试、替换和异常恢复。

**第二，Signing & Key Management。**

独立的密钥与签名基础设施。即使业务系统、数据库或者普通应用服务器被攻破，也不能直接获得平台资产的控制权。

**第三，Wallet Reconciliation。**

持续核对链上实际资产、钱包内部记录、充值提币订单和 Ledger，确保每一笔资产都能追踪。

## **十五、接下来建议深入的三个设计问题**

我建议下一步不要急着写代码，而是把以下三个核心问题设计清楚：

1. **钱包与密钥体系：** HD Wallet 的地址派生、MPC/HSM 选型、热温冷钱包的密钥隔离、签名流程和多人审批。
2. **多链充值归集：** BTC UTXO、ETH ERC-20 Gas Funding、SOL SPL Token Account 的具体实现和数据库设计。
3. **提币与资金安全：** 提币状态机、Nonce/UTXO 并发管理、风控、签名授权、广播确认及 Ledger 账务处理。

其中，我建议先深入第一个问题，因为它决定整个系统的安全边界和后续架构。

**还有一个需要提前明确的架构选择：**

**1. 钱包托管模式**

完全自研、自托管（自己管理 MPC/HSM）

自研钱包系统 + 第三方 MPC 托管

主要依赖第三方托管平台

**2. 预期业务规模**

初创交易所，用户量 10 万以内

中型交易所，用户量 100 万级

大型交易所，用户量千万至亿级

**3. 签名基础设施**

MPC 为主

HSM 为主

MPC + HSM 混合方案

按此方案继续深入设计

这三个选择会直接影响钱包部署、密钥管理、网络隔离、签名授权以及整体成本。我的初步倾向是：**自研钱包业务体系 + MPC 为主、HSM 作为关键基础设施补充 + 冷钱包离线多方签名**。