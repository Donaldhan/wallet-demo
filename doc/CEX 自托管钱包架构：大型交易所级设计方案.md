# **CEX 自托管钱包架构：大型交易所级设计方案**

根据你确定的三个条件：

- **托管模式：Self-Custody**，平台完全自主控制钱包、私钥和资产。
- **业务规模：Large**，面向千万至亿级用户，7×24 小时全球服务。
- **签名基础设施：MPC + HSM Hybrid**，MPC 负责分布式密钥控制，HSM 负责硬件安全边界及关键密码学操作。

我建议把这套系统定位为：

**Institutional-Grade Digital Asset Custody Platform（机构级数字资产托管平台）**

这里有一个重要的架构判断：

不要把钱包系统设计成一个 `Wallet Service`，而应该建设成一个独立的 **Custody Platform**，它管理的不只是地址和余额，而是平台全部链上资产的控制权。

它应该具备五个核心能力：

1. Wallet Management：钱包、地址、账户和资产管理。
2. Key Management：密钥生成、派生、备份、轮换和恢复。
3. Signing Infrastructure：签名授权、MPC 协议、HSM 保护。
4. Transaction Orchestration：交易构建、签名、广播和确认。
5. Asset Security：资产限额、审批、风险控制、核对及紧急冻结。

## **一、总体架构设计**

### **1.1 核心架构**

我建议采用控制面（Control Plane）和数据面（Data Plane）分离的架构。

- Control Plane：管理钱包、密钥、策略、审批和安全配置。
- Data Plane：处理实际交易、签名请求、广播和链上状态。

这种分离的价值是：即使交易处理系统遭受攻击，也不意味着攻击者可以直接修改钱包策略或者取得密钥控制权。

## **CEX Custody Platform**

**Control Plane — 控制面**

Wallet Registry

Key Management

Policy Management

Approval Workflow

Security Administration

Audit & Compliance

**Data Plane — 交易数据面**

Deposit Scanner

Address Service

Transaction Builder

Transaction Orchestrator

Withdrawal Engine

Consolidation Engine

**Security Boundary — 安全边界**

**MPC Cluster**

分布式密钥分片与联合签名

**HSM Cluster**

硬件密钥保护与密码学操作

独立身份认证 · 网络隔离 · 签名策略验证 · 审计

**Blockchain Network**

BTC

EVM

SOL

这里还需要增加一个重要边界：

**MPC 和 HSM 不是简单地串联起来就构成 Hybrid。**

例如，HSM 可以负责保护 MPC 节点的长期身份密钥、加密存储密钥分片、执行硬件支持的密码学操作；MPC 则负责联合签名。

但如果将整个 MPC 私钥分片集中保存在一个 HSM 中，或者由一个管理服务同时控制所有参与方，分布式安全属性就会被削弱。

因此必须明确每个组件的信任边界。

### **1.2 服务拆分**

建议按照以下领域划分微服务：

| 服务                       | 核心职责      | 安全等级 |
| ------------------------ | --------- | ---- |
| Wallet Registry          | 钱包及地址注册   | 高    |
| Address Service          | 充值地址分配、派生 | 高    |
| Key Management           | 密钥生命周期管理  | 极高   |
| Signing Gateway          | 签名请求接入    | 极高   |
| MPC Coordinator          | MPC 协议协调  | 极高   |
| HSM Adapter              | HSM 操作适配  | 极高   |
| Policy Engine            | 签名策略和交易规则 | 极高   |
| Approval Service         | 多人审批      | 极高   |
| Transaction Builder      | 链上交易构建    | 高    |
| Transaction Orchestrator | 交易生命周期    | 高    |
| Broadcast Service        | 交易广播      | 高    |
| Wallet Monitor           | 余额、资产监控   | 高    |
| Reconciliation           | 钱包资产核对    | 高    |

不建议将 MPC Coordinator、Signing Gateway、Policy Engine 全部合并成一个服务。

同时，服务拆分也不等于必须部署成大量微服务。可以先按安全边界拆分部署单元，再逐步独立扩展。

# **二、钱包分层设计**

我建议将钱包体系分成五层，而不是仅仅分成热、温、冷三级。

| 层级 | 名称              | 作用          |
| -- | --------------- | ----------- |
| L1 | Deposit Wallet  | 用户充值地址      |
| L2 | Hot Wallet      | 日常提币和支付     |
| L3 | Warm Wallet     | 资金归集及运营调度   |
| L4 | Cold Wallet     | 长期资产储备      |
| L5 | Recovery Wallet | 灾难恢复和应急资产控制 |

其中，Recovery Wallet 不应该简单理解为第五种日常钱包。它是独立的灾备密钥与恢复控制体系，不能成为绕过冷钱包审批的后门。

## **2.1 钱包资金流向**

## **Wallet Fund Flow**

**L1 Deposit Wallet**

用户充值地址 · 资金入口

自动归集

**L3 Warm Wallet**

资金集中管理 · 归集目的地

资金调度

**L2 Hot Wallet**

日常提币

**L4 Cold Wallet**

长期储备

应急恢复及人工授权流程

**L5 Recovery Domain**

独立灾备、密钥恢复、应急授权

注意资金流向并不是严格单向的：

- Deposit → Warm：日常自动归集。
- Deposit → Hot：可配置的小额直接归集。
- Warm → Hot：补充流动性。
- Hot → Warm：超过储备上限时转出。
- Warm → Cold：储备资产转移。
- Cold → Warm：需要严格审批的资产调拨。

## **2.2 热钱包设计**

热钱包是高频交易钱包，也是主要攻击目标。

建议采用：

- MPC 联合签名。
- HSM 保护各参与方的身份密钥和敏感密钥材料。
- 独立签名网络。
- 自动化交易策略。
- 单笔、单日、单小时额度控制。
- 提币地址白名单。
- 全局熔断。

热钱包不建议只有一个地址。

可以按链、资产和业务用途分组：

```plaintext
Hot Wallet Cluster
│
├── BTC
│   ├── BTC-HOT-001
│   ├── BTC-HOT-002
│   └── BTC-HOT-003
│
├── ETH
│   ├── ETH-HOT-001
│   ├── ETH-HOT-002
│   └── ETH-HOT-003
│
└── SOL
    ├── SOL-HOT-001
    ├── SOL-HOT-002
    └── SOL-HOT-003
```

这样可以实现：

- 资产隔离。
- 并行交易。
- 风险分区。
- 维护窗口隔离。
- 单钱包故障隔离。

但不要为了并行而无限增加钱包数量。每增加一个钱包，都增加密钥管理、余额监控、Gas 管理和对账复杂度。

## **2.3 温钱包设计**

温钱包是整个资金调度体系的核心。

建议分为：

```plaintext
Warm Wallet
│
├── Collection Wallet
│   └── 充值归集
│
├── Liquidity Reserve
│   └── 热钱包资金储备
│
├── Operational Wallet
│   └── 运营资金调拨
│
└── Settlement Wallet
    └── 特定资金结算
```

温钱包可以保持在线，但签名权限应显著高于热钱包。

例如：

- 热钱包：满足预授权策略后自动签名。
- 温钱包：满足策略后，要求独立审批或额外授权。
- 冷钱包：离线签名及多人授权。

## **2.4 冷钱包设计**

冷钱包是平台主要资产储备区。

推荐架构：

```plaintext
Cold Wallet
│
├── Offline Signing Device A
├── Offline Signing Device B
├── Independent Backup Domain
└── Multi-person Approval
```

冷钱包要求：

1. 离线生成密钥。
2. 离线签名。
3. 多人授权。
4. 签名前核验交易摘要。
5. 签名结果通过受控介质导出。
6. 在线系统广播签名交易。
7. 交易结果由独立链上节点核对。

冷钱包不能依赖普通在线业务服务来完成密钥恢复。

# **三、密钥体系设计（Key Management）**

这是整个架构最核心的部分。

我建议建立独立的 Key Management Domain，不能让 Wallet Service 直接管理密钥，也不能让普通业务数据库承担密钥存储职责。

## **3.1 密钥层级**

首先区分四种密钥：

| 密钥类型           | 用途          | 存储位置        |
| -------------- | ----------- | ----------- |
| Root Key       | 根密钥材料       | 离线安全环境      |
| Wallet Key     | 钱包控制密钥      | MPC 分布式密钥体系 |
| Child Key      | 派生地址对应的密钥   | MPC 派生体系    |
| Encryption Key | 加密密钥分片及敏感数据 | HSM / KMS   |

建议建立如下结构：

## **Key Hierarchy**

**Root Key Material**

离线生成、严格备份、不可用于日常签名

BTC Root

EVM Root

SOL Root

Hot Domain

Warm Domain

Cold Domain

**Wallet Key / MPC Key**

每个安全域独立密钥体系

**Child Keys / Addresses**

BTC、ETH、SOL 地址派生

这里有一个重要调整：

图中的 Root Key 应理解为密钥管理体系的根信任材料，而不是要求所有链、所有钱包共享同一个可以派生全部私钥的 Master Private Key。

我更建议：

- BTC、EVM、SOL 使用独立根密钥域。
- 热、温、冷钱包使用独立的密钥域或独立密钥实例。
- 不同业务环境（生产、测试、灾备）彻底隔离。
- 不允许一个根密钥泄露后控制全部平台资产。

尤其要注意：如果热钱包、温钱包、冷钱包最终都由同一个根私钥派生，那么表面上虽然是三级钱包，实际上仍然存在单点密钥风险。

## **3.2 MPC 密钥分片设计**

以 3 方 MPC、2 方参与即可完成签名为例：

## **2-of-3 Threshold MPC**

**Distributed Private Key**

完整私钥不由单个参与方持有

**Party A**

Share A

独立安全域 A

**Party B**

Share B

独立安全域 B

**Party C**

Share C

独立安全域 C

**Threshold Signing**

满足门限后联合生成完整签名

2-of-3 只是示例，并不是所有钱包都应该采用这个配置。

针对大型交易所，我建议根据钱包等级设计：

| 钱包  | 初步建议            | 签名控制          |
| --- | --------------- | ------------- |
| 热钱包 | 2-of-3          | 自动策略授权 + 多方签名 |
| 温钱包 | 2-of-3 或 3-of-5 | 额外审批 + 多方签名   |
| 冷钱包 | 3-of-5 或更严格     | 离线审批 + 多方签名   |

这里需要特别区分：

- MPC 门限决定多少参与方可以联合签名。
- 业务审批决定一笔交易是否允许执行。
- HSM 保护参与方的密钥材料和密码学操作环境。

三者共同构成安全体系。

### **MPC 参与方的部署**

我建议参与方不要仅仅部署在同一 Kubernetes 集群的不同 Pod。

例如：

```plaintext
MPC Party A
  Region A
  Independent Security Account
  HSM A
  Independent Admin

MPC Party B
  Region B
  Independent Security Account
  HSM B
  Independent Admin

MPC Party C
  Recovery / Security Region
  HSM C
  Independent Admin
```

需要确保：

- 不同参与方有独立身份。
- 不同参与方具有独立网络边界。
- 管理员权限不能相互继承。
- 不能通过一个 Kubernetes Admin 控制全部参与方。
- 不能通过一个 KMS Master Key 解密所有密钥分片。
- MPC 通信必须认证、加密，并防止重放。
- MPC 协议必须支持恶意参与方安全模型，而不只是半诚实模型。

如果采用 2-of-3，应该验证在单个参与方被完全攻破时，攻击者无法独立完成签名。

## **3.3 HSM 在 Hybrid 架构中的职责**

我不建议把 HSM 简单定义成 MPC 的备份。

建议明确分工：

**MPC 负责**

- 分布式私钥控制。
- 联合签名协议。
- 密钥分片更新。
- 密钥轮换。
- 签名参与方协调。

**HSM 负责**

- 保护 MPC 节点身份密钥。
- 加密存储 MPC 密钥分片。
- 保护敏感加密密钥。
- 执行受支持的密码学操作。
- 提供硬件安全边界和操作审计。

需要强调一个实现细节：

HSM 并不天然支持所有 MPC 协议。尤其是阈值 ECDSA、阈值 EdDSA，不同厂商的 HSM 能力、接口和协议集成方式可能差异很大。

因此，采购前必须验证实际密码学曲线、协议实现、密钥导入导出策略及硬件安全边界。

可以将 FIPS 140-3 作为密码模块安全评估参考，但不能把 FIPS 认证等同于整个钱包系统安全。

[image](https://www.google.com/s2/favicons?domain=https://csrc.nist.gov\&sz=32)

NIST计算机安全资源中心+1



## **3.4 BTC、ETH、SOL 的密钥兼容性**

这是多链钱包架构必须提前解决的问题。

| 链   | 曲线 / 签名                             | 派生体系        | MPC 设计关注点             |
| --- | ----------------------------------- | ----------- | --------------------- |
| BTC | secp256k1 / ECDSA 或 Taproot Schnorr | BIP32       | ECDSA 阈值签名、Schnorr 支持 |
| ETH | secp256k1 / ECDSA                   | BIP32 类派生   | ECDSA 阈值签名            |
| SOL | Ed25519                             | SLIP-0010 等 | EdDSA 阈值签名            |

BTC 和 ETH 可以在满足协议与派生条件时共享底层曲线技术，但不应该共享同一钱包安全域。

SOL 使用 Ed25519，与 BTC、ETH 的 secp256k1 不同。必须选择支持 EdDSA 的 MPC 方案。

参考：

- [BIP-32：HD Wallet](https://bitcoin.org/bip/32/?utm_source=chatgpt.com)
- [Solana Wallets & Signatures](https://solana.com/developers/docs/core/wallets?utm_source=chatgpt.com)
- [Solana Transactions](https://solana.com/developers/docs/core/transactions?utm_source=chatgpt.com)

尤其要注意 Ed25519 的派生路径与 BIP32 不同，不能把 ETH 的地址派生实现直接复用到 SOL。

另外，MPC 密钥生成、派生和备份需要整体设计：

**不能只验证 MPC 能否签名，还要验证 MPC 能否安全支持目标链所要求的密钥派生体系。**

## **3.5 密钥生命周期**

建议采用以下状态机：

```plaintext
GENERATING
    |
    v
GENERATED
    |
    v
DISTRIBUTED
    |
    v
ACTIVE
    |
    +------> ROTATING
    |            |
    |            v
    |        NEW_ACTIVE
    |
    +------> SUSPENDED
    |
    +------> COMPROMISED
    |
    +------> RETIRED
    |
    +------> DESTROYED
```

对于已经有资金的地址，即使密钥被标记为 RETIRED，也不能直接删除其控制能力。

必须保留历史地址的支出、退款、找零和恢复能力，直到该地址资产迁移完成，并经过审计确认。

密钥生命周期应参考 NIST SP 800-57 的生成、存储、分发、使用、恢复和销毁等管理要求。

[image](https://www.google.com/s2/favicons?domain=https://csrc.nist.gov\&sz=32)

General+1



# **四、签名系统详细设计**

我建议把签名系统建设成独立的 Signing Platform。

它不关心用户充值、提币的业务细节，只关心：

**谁请求签名、为什么签名、签什么内容、谁批准、使用哪个钱包、是否符合策略。**

## **4.1 签名系统内部模块**

```plaintext
Signing Platform
│
├── Signing Gateway
│   ├── Authentication
│   ├── Authorization
│   └── Request Validation
│
├── Transaction Decoder
│   ├── BTC Decoder
│   ├── EVM Decoder
│   └── SOL Decoder
│
├── Policy Engine
│   ├── Wallet Policy
│   ├── Asset Policy
│   ├── Address Policy
│   ├── Amount Policy
│   └── Fee Policy
│
├── Approval Engine
│   ├── Auto Approval
│   ├── Multi-person Approval
│   └── Emergency Approval
│
├── MPC Coordinator
│   ├── Key Selection
│   ├── Party Selection
│   └── Signing Session
│
├── HSM Adapter
│   ├── Key Encryption
│   ├── Identity Protection
│   └── Cryptographic Operations
│
└── Signing Audit
```

需要注意，Transaction Decoder 和 Policy Engine 最好部署在签名安全域中，不能只依赖业务系统提供的解析结果。

## **4.2 签名流程**

我建议将整个流程设计为两阶段授权：

- 第一阶段：交易意图审批。
- 第二阶段：密码学签名授权。

具体流程：

## **Signing Workflow**

1. **Transaction Intent**

   业务系统提交交易意图，包括业务订单、钱包、币种、金额和目标地址。
2. **Transaction Build**

   Chain Adapter 构建未签名交易。
3. **Independent Decode**

   Signing Platform 独立解析交易，重新计算交易摘要。
4. **Policy Evaluation**

   校验钱包权限、地址白名单、金额、手续费、合约和交易风险。
5. **Approval**

   根据策略执行自动审批或多人审批。
6. **Signing Authorization**

   生成绑定交易摘要、钱包、策略版本、有效期的一次性授权。
7. **MPC + HSM**

   MPC 参与方执行联合签名，HSM 提供相应的硬件密钥保护。
8. **Signature Verification**

   验证签名与预期公钥、交易摘要匹配。
9. **Broadcast**

   将签名交易交给独立广播服务。

## **4.3 Transaction Intent 数据结构**

建议所有签名请求首先形成统一的交易意图：

```java
public class TransactionIntent {

    private String intentId;

    private String businessType;
    private String businessOrderId;

    private String walletId;
    private String chainId;
    private String assetId;

    private String fromAddress;
    private String toAddress;

    // 原始链上单位
    private String amount;

    // 手续费上限
    private String maxFee;

    // 交易类型
    private String transactionType;

    // 合约地址
    private String contractAddress;

    // 交易数据摘要
    private String transactionDigest;

    // 策略版本
    private String policyVersion;

    // 审批编号
    private String approvalId;
}
```

实际生产中，不能只把 `transactionDigest` 作为业务系统传入的可信字段。

签名平台必须根据完整交易字节自行解析、规范化和计算摘要。

例如 EVM 交易：

```plaintext
EVM Transaction
    |
    +-- chainId
    +-- nonce
    +-- to
    +-- value
    +-- gasLimit
    +-- maxFeePerGas
    +-- maxPriorityFeePerGas
    +-- data
    |
    v
Canonical Transaction Decode
    |
    v
Policy Validation
    |
    v
Transaction Digest
    |
    v
MPC Signing
```

特别要防止：

- chainId 被替换。
- nonce 被修改。
- 接收地址被修改。
- Token 合约被替换。
- calldata 被修改。
- 手续费被恶意提高。
- 交易类型从转账变成合约授权。

## **4.4 三条链的签名特殊处理**

### **BTC**

BTC 需要先构建 PSBT（Partially Signed Bitcoin Transaction）。

推荐流程：

```plaintext
UTXO Selection
     |
     v
PSBT Construction
     |
     v
Input Verification
     |
     v
Output Verification
     |
     v
Change Address Verification
     |
     v
Fee Verification
     |
     v
MPC Signing
     |
     v
PSBT Finalization
     |
     v
Broadcast
```

必须验证：

- 每个输入 UTXO 是否属于本平台钱包。
- 输入是否已经被其他交易锁定。
- 输出地址是否符合业务意图。
- 找零地址是否属于平台。
- 矿工费是否在允许范围内。
- 是否存在意外输出。

BTC 的找零地址也必须纳入签名安全校验，不能只校验外部接收地址。

### **ETH**

ETH 需要重点解决 Nonce 和 EIP-1559 Gas。

```plaintext
Nonce Manager
     |
     v
Transaction Builder
     |
     v
EVM Decoder
     |
     v
Policy Engine
     |
     v
MPC ECDSA Signing
     |
     v
Raw Transaction
     |
     v
Broadcast
```

对于 ERC-20：

必须解析 calldata，确认：

```plaintext
contractAddress
method = transfer
recipient
amount
```

不能只检查交易的 `to` 地址，因为 `to` 是 Token 合约，而不是最终的收款人。

### **SOL**

SOL 使用 Ed25519 签名，签名对象是序列化后的 Transaction Message。

建议：

```plaintext
Transaction Builder
     |
     v
Message Decoder
     |
     v
Program ID Verification
     |
     v
Account Verification
     |
     v
Instruction Verification
     |
     v
MPC EdDSA Signing
     |
     v
Signature Assembly
     |
     v
Broadcast
```

重点检查：

- Fee Payer。
- Required Signers。
- Program ID。
- Account Keys。
- System Transfer。
- SPL Token Transfer。
- Compute Budget。
- Priority Fee。
- Blockhash。

Solana 官方文档明确说明，签名是对交易 Message 的签名，交易还受到 Blockhash 有效期等条件约束。

[image](https://www.google.com/s2/favicons?domain=https://solana.com\&sz=32)

Solana Developer Docs+1



因此，SOL 交易不能像 BTC 那样仅仅围绕交易输出进行安全校验。

## **4.5 签名授权与防重放**

每次签名都必须有唯一的 Sign Request ID。

建议：

```plaintext
SignRequest
    |
    +-- requestId
    +-- intentId
    +-- walletId
    +-- transactionDigest
    +-- policyVersion
    +-- approvalId
    +-- nonce / UTXO / blockhash
    +-- expiration
    |
    v
One-time Signing Authorization
```

授权需要：

- 一次性使用。
- 有效期控制。
- 与交易摘要绑定。
- 与钱包绑定。
- 与策略版本绑定。
- 与业务订单绑定。
- 与签名会话绑定。

任何字段发生变化，都需要重新走授权流程。

# **五、钱包数据库模型设计**

对于大型 CEX，我不建议用一张 `wallet` 表承载所有钱包信息。

需要把以下概念分离：

```plaintext
Wallet Domain
    |
    +-- Wallet
    |
    +-- Wallet Address
    |
    +-- Key Set
    |
    +-- MPC Participants
    |
    +-- Signing Policy
    |
    +-- Transaction Intent
    |
    +-- Signing Request
    |
    +-- Chain Transaction
```

另外，钱包管理数据库与 MPC 密钥分片存储必须完全分离。

下面按 MySQL 8.x 设计。

## **5.1 钱包域表**

### **wallet_domain**

管理钱包的安全域。

```sql
CREATE TABLE wallet_domain (
    id BIGINT NOT NULL AUTO_INCREMENT,
    domain_code VARCHAR(64) NOT NULL,
    domain_name VARCHAR(128) NOT NULL,

    domain_type VARCHAR(32) NOT NULL
        COMMENT 'HOT/WARM/COLD/RECOVERY',

    security_level INT NOT NULL,

    region_code VARCHAR(32) NOT NULL,

    status VARCHAR(32) NOT NULL,

    created_at DATETIME(3) NOT NULL,
    updated_at DATETIME(3) NOT NULL,

    PRIMARY KEY (id),
    UNIQUE KEY uk_domain_code (domain_code)
) ENGINE=InnoDB;
```

### **wallet**

```sql
CREATE TABLE wallet (
    id BIGINT NOT NULL AUTO_INCREMENT,

    wallet_code VARCHAR(64) NOT NULL,
    wallet_name VARCHAR(128) NOT NULL,

    domain_id BIGINT NOT NULL,

    chain_code VARCHAR(32) NOT NULL,

    wallet_type VARCHAR(32) NOT NULL
        COMMENT 'DEPOSIT/HOT/WARM/COLD',

    key_set_id BIGINT NOT NULL,

    derivation_path VARCHAR(256),

    address_count BIGINT NOT NULL DEFAULT 0,

    wallet_status VARCHAR(32) NOT NULL,

    created_at DATETIME(3) NOT NULL,
    updated_at DATETIME(3) NOT NULL,

    PRIMARY KEY (id),
    UNIQUE KEY uk_wallet_code (wallet_code),
    KEY idx_domain_chain (domain_id, chain_code)
) ENGINE=InnoDB;
```

### **wallet_address**

```sql
CREATE TABLE wallet_address (
    id BIGINT NOT NULL AUTO_INCREMENT,

    wallet_id BIGINT NOT NULL,

    user_id BIGINT,

    chain_code VARCHAR(32) NOT NULL,

    address VARCHAR(256) NOT NULL,

    address_index BIGINT,

    derivation_path VARCHAR(256),

    address_type VARCHAR(32) NOT NULL
        COMMENT 'DEPOSIT/CHANGE/HOT/WARM/COLD',

    address_status VARCHAR(32) NOT NULL,

    created_at DATETIME(3) NOT NULL,

    PRIMARY KEY (id),

    UNIQUE KEY uk_chain_address (chain_code, address),

    UNIQUE KEY uk_wallet_index (wallet_id, address_index),

    KEY idx_user_chain (user_id, chain_code)
) ENGINE=InnoDB;
```

这里建议进一步建立 `wallet_address_asset`，维护一个地址支持哪些资产。

例如 ETH 地址可以同时支持 ETH、USDT、USDC，不需要重复创建三条地址记录。

## **5.2 密钥管理表**

密钥管理数据库只存储密钥元数据，不存储私钥或 MPC 分片明文。

### **key_set**

```sql
CREATE TABLE key_set (
    id BIGINT NOT NULL AUTO_INCREMENT,

    key_set_code VARCHAR(64) NOT NULL,

    chain_code VARCHAR(32) NOT NULL,

    algorithm VARCHAR(32) NOT NULL
        COMMENT 'ECDSA/EDDSA/SCHNORR',

    curve_name VARCHAR(32) NOT NULL
        COMMENT 'SECP256K1/ED25519',

    key_type VARCHAR(32) NOT NULL
        COMMENT 'MPC/HSM/OFFLINE',

    threshold_m INT NOT NULL,
    participant_n INT NOT NULL,

    public_key VARCHAR(512),

    key_version INT NOT NULL,

    key_status VARCHAR(32) NOT NULL,

    created_at DATETIME(3) NOT NULL,
    updated_at DATETIME(3) NOT NULL,

    PRIMARY KEY (id),

    UNIQUE KEY uk_key_version (
        key_set_code,
        key_version
    )
) ENGINE=InnoDB;
```

### **key_participant**

```sql
CREATE TABLE key_participant (
    id BIGINT NOT NULL AUTO_INCREMENT,

    key_set_id BIGINT NOT NULL,

    participant_code VARCHAR(64) NOT NULL,

    security_domain VARCHAR(128) NOT NULL,

    hsm_cluster_id VARCHAR(128),

    hsm_key_reference VARCHAR(256),

    participant_status VARCHAR(32) NOT NULL,

    created_at DATETIME(3) NOT NULL,

    PRIMARY KEY (id),

    UNIQUE KEY uk_key_participant (
        key_set_id,
        participant_code
    )
) ENGINE=InnoDB;
```

这里的 `hsm_key_reference` 只是 HSM 内部对象的引用，不是密钥本身。

MPC 分片应由对应参与方独立保管，数据库不应该保存能够还原所有分片的材料。

### **key_ceremony**

```sql
CREATE TABLE key_ceremony (
    id BIGINT NOT NULL AUTO_INCREMENT,

    ceremony_id VARCHAR(64) NOT NULL,

    key_set_id BIGINT NOT NULL,

    ceremony_type VARCHAR(32) NOT NULL
        COMMENT 'DKG/REFRESH/ROTATION/RECOVERY',

    participant_count INT NOT NULL,

    threshold_m INT NOT NULL,

    ceremony_status VARCHAR(32) NOT NULL,

    initiated_by VARCHAR(64),

    approved_by VARCHAR(512),

    started_at DATETIME(3),

    completed_at DATETIME(3),

    created_at DATETIME(3) NOT NULL,

    PRIMARY KEY (id),

    UNIQUE KEY uk_ceremony_id (ceremony_id)
) ENGINE=InnoDB;
```

这里不保存 DKG 或 MPC 协议中的敏感中间材料，只保存流程元数据和审计引用。

## **5.3 策略和审批表**

### **signing_policy**

```sql
CREATE TABLE signing_policy (
    id BIGINT NOT NULL AUTO_INCREMENT,

    policy_code VARCHAR(64) NOT NULL,

    wallet_domain_id BIGINT NOT NULL,

    chain_code VARCHAR(32) NOT NULL,

    business_type VARCHAR(32) NOT NULL,

    single_tx_limit VARCHAR(78),

    daily_limit VARCHAR(78),

    hourly_limit VARCHAR(78),

    require_approval TINYINT NOT NULL,

    approval_threshold INT NOT NULL,

    policy_version INT NOT NULL,

    policy_status VARCHAR(32) NOT NULL,

    effective_at DATETIME(3),

    created_at DATETIME(3) NOT NULL,

    PRIMARY KEY (id),

    UNIQUE KEY uk_policy_version (
        policy_code,
        policy_version
    )
) ENGINE=InnoDB;
```

这里金额采用字符串存储原始整数单位，避免 uint256 等链上数值精度丢失。生产环境也可以采用固定 32 字节无符号大端编码，但需要统一应用层比较和序列化规则。

### **transaction_approval**

```sql
CREATE TABLE transaction_approval (
    id BIGINT NOT NULL AUTO_INCREMENT,

    approval_id VARCHAR(64) NOT NULL,

    business_order_id VARCHAR(64) NOT NULL,

    transaction_digest VARCHAR(128) NOT NULL,

    policy_id BIGINT NOT NULL,

    approval_status VARCHAR(32) NOT NULL,

    required_approvers INT NOT NULL,

    approved_count INT NOT NULL DEFAULT 0,

    expires_at DATETIME(3) NOT NULL,

    created_at DATETIME(3) NOT NULL,

    updated_at DATETIME(3) NOT NULL,

    PRIMARY KEY (id),

    UNIQUE KEY uk_approval_id (approval_id),

    KEY idx_business_order (business_order_id)
) ENGINE=InnoDB;
```

### **transaction_approval_record**

记录每个审批人的独立审批动作：

```sql
CREATE TABLE transaction_approval_record (
    id BIGINT NOT NULL AUTO_INCREMENT,

    approval_id VARCHAR(64) NOT NULL,

    approver_id VARCHAR(64) NOT NULL,

    approval_action VARCHAR(32) NOT NULL,

    approved_digest VARCHAR(128) NOT NULL,

    created_at DATETIME(3) NOT NULL,

    PRIMARY KEY (id),

    UNIQUE KEY uk_approval_operator (
        approval_id,
        approver_id
    )
) ENGINE=InnoDB;
```

审批人与交易发起人、策略管理员、签名运维人员之间需要设置职责冲突规则，不能简单地只检查审批人数。

## **5.4 签名请求表**

这是签名平台最重要的数据模型之一。

### **sign_request**

```sql
CREATE TABLE sign_request (
    id BIGINT NOT NULL AUTO_INCREMENT,

    request_id VARCHAR(64) NOT NULL,

    intent_id VARCHAR(64) NOT NULL,

    business_type VARCHAR(32) NOT NULL,

    business_order_id VARCHAR(64) NOT NULL,

    wallet_id BIGINT NOT NULL,

    key_set_id BIGINT NOT NULL,

    chain_code VARCHAR(32) NOT NULL,

    transaction_digest VARCHAR(128) NOT NULL,

    approval_id VARCHAR(64),

    policy_version INT NOT NULL,

    sign_status VARCHAR(32) NOT NULL,

    expires_at DATETIME(3) NOT NULL,

    signed_at DATETIME(3),

    created_at DATETIME(3) NOT NULL,

    updated_at DATETIME(3) NOT NULL,

    PRIMARY KEY (id),

    UNIQUE KEY uk_request_id (request_id),

    UNIQUE KEY uk_intent_id (intent_id),

    KEY idx_business_order (business_order_id),

    KEY idx_wallet_status (wallet_id, sign_status)
) ENGINE=InnoDB;
```

### **mpc_sign_session**

```sql
CREATE TABLE mpc_sign_session (
    id BIGINT NOT NULL AUTO_INCREMENT,

    session_id VARCHAR(64) NOT NULL,

    request_id VARCHAR(64) NOT NULL,

    key_set_id BIGINT NOT NULL,

    protocol_version VARCHAR(64) NOT NULL,

    participant_count INT NOT NULL,

    threshold_m INT NOT NULL,

    session_status VARCHAR(32) NOT NULL,

    started_at DATETIME(3),

    completed_at DATETIME(3),

    failure_code VARCHAR(64),

    created_at DATETIME(3) NOT NULL,

    PRIMARY KEY (id),

    UNIQUE KEY uk_session_id (session_id),

    KEY idx_request_id (request_id)
) ENGINE=InnoDB;
```

### **mpc_sign_participant_record**

```sql
CREATE TABLE mpc_sign_participant_record (
    id BIGINT NOT NULL AUTO_INCREMENT,

    session_id VARCHAR(64) NOT NULL,

    participant_code VARCHAR(64) NOT NULL,

    participant_status VARCHAR(32) NOT NULL,

    hsm_operation_id VARCHAR(128),

    started_at DATETIME(3),

    completed_at DATETIME(3),

    failure_code VARCHAR(64),

    created_at DATETIME(3) NOT NULL,

    PRIMARY KEY (id),

    UNIQUE KEY uk_session_participant (
        session_id,
        participant_code
    )
) ENGINE=InnoDB;
```

特别注意：

`mpc_sign_participant_record` 只能保存参与方操作结果、时间、HSM 操作引用等审计信息。

不能保存：

- MPC 私钥分片。
- 临时签名随机数。
- ECDSA 预计算敏感材料。
- MPC 协议中的敏感中间值。
- 可以恢复私钥的协议状态。

尤其 ECDSA MPC 中，Nonce 及其预计算材料泄露可能直接导致私钥泄露。签名协议需要严格的随机数生成、一次性使用和防重放机制。

## **5.5 交易意图及链上交易表**

建议将业务交易意图、签名请求、链上交易三个实体分开。

### **transaction_intent**

```sql
CREATE TABLE transaction_intent (
    id BIGINT NOT NULL AUTO_INCREMENT,

    intent_id VARCHAR(64) NOT NULL,

    business_type VARCHAR(32) NOT NULL,

    business_order_id VARCHAR(64) NOT NULL,

    wallet_id BIGINT NOT NULL,

    chain_code VARCHAR(32) NOT NULL,

    asset_id BIGINT NOT NULL,

    from_address VARCHAR(256) NOT NULL,

    to_address VARCHAR(256) NOT NULL,

    amount VARCHAR(78) NOT NULL,

    max_fee VARCHAR(78),

    transaction_type VARCHAR(32) NOT NULL,

    transaction_digest VARCHAR(128),

    intent_status VARCHAR(32) NOT NULL,

    created_at DATETIME(3) NOT NULL,

    updated_at DATETIME(3) NOT NULL,

    PRIMARY KEY (id),

    UNIQUE KEY uk_intent_id (intent_id),

    KEY idx_business_order (
        business_type,
        business_order_id
    ),

    KEY idx_wallet (wallet_id, created_at)
) ENGINE=InnoDB;
```

### **chain_transaction**

```sql
CREATE TABLE chain_transaction (
    id BIGINT NOT NULL AUTO_INCREMENT,

    chain_tx_id VARCHAR(64) NOT NULL,

    intent_id VARCHAR(64) NOT NULL,

    wallet_id BIGINT NOT NULL,

    chain_code VARCHAR(32) NOT NULL,

    tx_hash VARCHAR(128),

    nonce VARCHAR(78),

    block_height BIGINT,

    block_hash VARCHAR(128),

    transaction_status VARCHAR(32) NOT NULL,

    fee_amount VARCHAR(78),

    raw_tx_encrypted MEDIUMBLOB,

    broadcast_at DATETIME(3),

    confirmed_at DATETIME(3),

    created_at DATETIME(3) NOT NULL,

    updated_at DATETIME(3) NOT NULL,

    PRIMARY KEY (id),

    UNIQUE KEY uk_chain_tx_id (chain_tx_id),

    UNIQUE KEY uk_chain_tx_hash (chain_code, tx_hash),

    KEY idx_intent (intent_id),

    KEY idx_wallet_status (
        wallet_id,
        transaction_status
    )
) ENGINE=InnoDB;
```

`raw_tx_encrypted` 保存加密后的交易数据，不能保存明文私钥。还要注意 MySQL BLOB 不是天然安全存储，应该使用独立加密密钥、访问控制及密钥轮换。

### **transaction_broadcast_attempt**

广播也应该单独建模。

```sql
CREATE TABLE transaction_broadcast_attempt (
    id BIGINT NOT NULL AUTO_INCREMENT,

    chain_tx_id VARCHAR(64) NOT NULL,

    node_id VARCHAR(128) NOT NULL,

    attempt_no INT NOT NULL,

    broadcast_status VARCHAR(32) NOT NULL,

    response_code VARCHAR(64),

    response_message VARCHAR(512),

    broadcast_at DATETIME(3),

    created_at DATETIME(3) NOT NULL,

    PRIMARY KEY (id),

    UNIQUE KEY uk_tx_node_attempt (
        chain_tx_id,
        node_id,
        attempt_no
    )
) ENGINE=InnoDB;
```

这样可以区分：

- 交易构建成功。
- 签名成功。
- 节点接收成功。
- 节点广播超时。
- 其他节点发现交易。
- 最终上链确认。

## **5.6 链特定资源管理**

不建议把 BTC UTXO、ETH Nonce、SOL Blockhash 强行塞进同一个资源表。

它们的生命周期和并发控制完全不同。

### **BTC：wallet_utxo**

```sql
CREATE TABLE wallet_utxo (
    id BIGINT NOT NULL AUTO_INCREMENT,

    wallet_id BIGINT NOT NULL,

    txid VARCHAR(128) NOT NULL,

    vout INT NOT NULL,

    address VARCHAR(256) NOT NULL,

    amount VARCHAR(78) NOT NULL,

    utxo_status VARCHAR(32) NOT NULL,

    locked_by VARCHAR(64),

    lock_version BIGINT NOT NULL DEFAULT 0,

    created_at DATETIME(3) NOT NULL,

    updated_at DATETIME(3) NOT NULL,

    PRIMARY KEY (id),

    UNIQUE KEY uk_txid_vout (txid, vout),

    KEY idx_wallet_status (
        wallet_id,
        utxo_status
    )
) ENGINE=InnoDB;
```

UTXO 状态：

```plaintext
AVAILABLE
LOCKED
PENDING_SPEND
SPENT
INVALIDATED
```

必须在数据库事务内通过条件更新实现原子锁定，例如：

```sql
UPDATE wallet_utxo
SET utxo_status = 'LOCKED',
    locked_by = ?,
    lock_version = lock_version + 1
WHERE id = ?
  AND utxo_status = 'AVAILABLE';
```

检查受影响行数必须等于 1。

不能依赖先 SELECT 再 UPDATE 的普通流程，否则并发交易可能重复使用同一 UTXO。

### **ETH：wallet_nonce**

```sql
CREATE TABLE wallet_nonce (
    id BIGINT NOT NULL AUTO_INCREMENT,

    wallet_id BIGINT NOT NULL,

    chain_id VARCHAR(64) NOT NULL,

    nonce VARCHAR(78) NOT NULL,

    business_order_id VARCHAR(64),

    nonce_status VARCHAR(32) NOT NULL,

    reserved_at DATETIME(3),

    updated_at DATETIME(3) NOT NULL,

    PRIMARY KEY (id),

    UNIQUE KEY uk_wallet_nonce (
        wallet_id,
        chain_id,
        nonce
    )
) ENGINE=InnoDB;
```

状态：

```plaintext
RESERVED
SIGNED
BROADCASTED
CONFIRMED
REPLACED
RELEASED
```

需要建立钱包级 Nonce 分配协调机制。

注意：Nonce 不应仅仅由数据库中的 `MAX(nonce)+1` 计算，因为还需要处理链上已经存在但本地尚未记录的交易、替换交易、外部交易和节点间状态差异。

### **SOL：wallet_blockhash**

```sql
CREATE TABLE wallet_blockhash (
    id BIGINT NOT NULL AUTO_INCREMENT,

    wallet_id BIGINT NOT NULL,

    blockhash VARCHAR(128) NOT NULL,

    last_valid_block_height BIGINT NOT NULL,

    blockhash_status VARCHAR(32) NOT NULL,

    created_at DATETIME(3) NOT NULL,

    PRIMARY KEY (id),

    KEY idx_wallet_status (
        wallet_id,
        blockhash_status
    )
) ENGINE=InnoDB;
```

SOL 还需要保存交易签名及其对应的 Blockhash 有效期，避免使用过期交易进行重复签名和广播。

## **5.7 数据库设计中的几个重要原则**

大型交易所的数据库设计，我建议遵循以下规则：

**第一，业务数据库与密钥数据库物理隔离。**

Wallet DB 可以保存 Key ID、Public Key、HSM Reference，但不保存私钥和 MPC 分片。

**第二，签名审计不可随意修改。**

审批、策略变更、签名操作等日志应同步进入独立的防篡改审计系统。

**第三，金额不能使用 DOUBLE、FLOAT。**

使用原始链上单位的精确整数编码，应用层统一采用 BigInteger 或等价的无损整数处理。

**第四，链上交易与业务订单采用一对多关系。**

特别是 ETH Replace-by-Nonce 交易、BTC RBF 以及重试场景。

**第五，状态变化必须有版本控制。**

对于关键业务对象，可以使用 `version` 实现乐观锁，并对关键状态变化采用条件更新。

**第六，不要让数据库成为密钥安全的信任根。**

数据库被攻破，不应该意味着攻击者就可以发起有效签名。

# **六、钱包安全策略引擎**

对于千万至亿级用户，不能依赖人工逐笔审核。

我建议将安全策略分成四层。

## **6.1 四层安全策略**

| 层级  | 策略     | 例子          |
| --- | ------ | ----------- |
| 钱包级 | 钱包资产限额 | 热钱包最大资产     |
| 资产级 | 币种限额   | BTC 每日提币上限  |
| 地址级 | 目的地址控制 | 白名单、黑名单     |
| 交易级 | 单笔交易规则 | 金额、手续费、合约方法 |

进一步加入动态风险因素：

- 用户风险等级。
- 提币地址历史。
- 设备指纹。
- IP 风险。
- 提币行为异常。
- 地址标签。
- 链上风险情报。
- 内部操作员风险。

## **6.2 风险决策示例**

例如：

```plaintext
Withdrawal Request
       |
       v
User Risk Check
       |
       v
Address Risk Check
       |
       v
Asset Limit Check
       |
       v
Wallet Balance Check
       |
       v
Fee Check
       |
       v
Policy Decision
       |
       +---- LOW RISK
       |       |
       |       v
       |   Auto Approval
       |
       +---- MEDIUM RISK
       |       |
       |       v
       |   Additional Approval
       |
       +---- HIGH RISK
       |       |
       |       v
       |   Manual Review
       |
       +---- CRITICAL
               |
               v
           Reject / Freeze
```

这里要避免一个设计误区：

**风控系统不能直接决定 MPC 节点是否签名。**

风控输出应该是经过认证的风险决策结果，由独立 Policy Engine 进行授权验证，最终生成绑定具体交易内容的签名授权。

这样可以避免风控服务被攻破后直接控制签名系统。

# **七、大型交易所的高可用与容灾设计**

对于亿级用户，钱包系统的可用性不能只看服务是否正常，还需要考虑签名基础设施能否在故障情况下安全恢复。

我建议采用多区域部署，但要特别注意：**钱包的高可用不能以牺牲密钥安全和交易唯一性为代价。**

## **7.1 多区域部署**

```plaintext
                   Global Traffic
                         |
             +-----------+-----------+
             |                       |
          Region A                Region B
             |                       |
       Wallet Services          Wallet Services
       Transaction Engine       Transaction Engine
       Blockchain Scanner       Blockchain Scanner
             |                       |
             +-----------+-----------+
                         |
                 Custody Control Plane
                         |
              +----------+----------+
              |                     |
          Signing A             Signing B
              |                     |
          MPC Party A           MPC Party B
              |                     |
             HSM A                 HSM B
              |
          MPC Party C
              |
             HSM C
```

实际部署时：

- Region A、B 可以运行无状态钱包业务服务。
- 区块链扫描可以多区域冗余。
- 交易意图可以多区域接收，但签名授权必须统一管理。
- MPC 参与方分布在独立安全域。
- 密钥恢复能力必须独立于普通业务区域。

特别需要注意：

不能因为 Region A 故障，就让 Region B 自动获得全部 MPC 分片。

灾备应该恢复系统的服务能力，而不是降低签名门限。

## **7.2 故障场景处理**

| 故障        | 处理策略            |
| --------- | --------------- |
| 业务服务故障    | 无状态服务切换         |
| MySQL 故障  | 主从切换、事务恢复       |
| Kafka 故障  | 消息持久化、消费恢复      |
| 区块链节点故障   | 多节点切换、数据交叉验证    |
| MPC 单节点故障 | 在安全门限允许时继续签名    |
| HSM 单设备故障 | 使用独立冗余设备        |
| MPC 多节点故障 | 暂停相关钱包签名        |
| 密钥分片泄露    | 隔离参与方、密钥轮换、资产迁移 |
| 冷钱包设备故障   | 按离线灾备流程恢复       |

这里我建议设定：

- 普通业务服务：跨区域快速恢复。
- 链上扫描服务：允许重复扫描和断点恢复。
- 热钱包签名：仅在达到安全门限且策略完整时恢复。
- 温钱包签名：额外审批后恢复。
- 冷钱包签名：始终执行独立恢复流程。

## **7.3 密钥恢复设计**

密钥恢复是 Self-Custody 架构的核心风险之一。

假设采用 2-of-3 MPC：

```plaintext
正常运行：

Party A + Party B
       |
       v
     Signing

Party C
   |
   +-- Independent Backup
```

当 Party A 故障：

```plaintext
Party B + Party C
       |
       v
     Signing
```

但这不代表可以把 Party A 的分片简单复制到 Party C。

应该区分：

1. 节点故障恢复。
2. 密钥分片备份恢复。
3. 密钥分片刷新。
4. 密钥重新生成。
5. 密钥泄露后的资产迁移。

对于 MPC，推荐使用协议支持的分片刷新或重新分发机制，确保旧分片按照协议要求失效。

如果私钥已经被怀疑泄露，单纯刷新分片未必足够，因为攻击者可能已经获得足以恢复原私钥的信息。

此时应考虑生成新的密钥、创建新地址，并将资产迁移到新的控制体系。

# **八、关键安全威胁模型**

我建议正式建设前进行一次 Threat Modeling。

重点不是只防外部黑客，还要防止业务系统被攻破、内部人员作恶、多个安全组件发生关联性失陷。

| 攻击场景          | 攻击目标     | 主要防御           |
| ------------- | -------- | -------------- |
| API 被入侵       | 非法创建提币   | 身份验证、业务风控      |
| Wallet DB 被入侵 | 修改钱包信息   | 签名端独立验证        |
| Policy DB 被入侵 | 修改签名规则   | 策略签名、版本锁定、独立审批 |
| MPC Party 被入侵 | 获取密钥分片   | 门限设计、独立安全域     |
| HSM 被攻破       | 获取敏感密钥材料 | 硬件保护、独立授权、密钥轮换 |
| 内部人员作恶        | 非法签名     | 职责分离、多方审批      |
| RPC 被污染       | 构造错误交易信息 | 多节点交叉验证        |
| 广播服务被攻破       | 广播恶意交易   | 签名前独立解析与授权     |
| CI/CD 被攻破     | 替换签名代码   | 软件供应链保护、双人发布   |
| 管理后台被攻破       | 修改白名单及限额 | 强认证、冷静期、独立审计   |

## **8.1 一个特别重要的安全原则**

假设攻击者已经拿到了：

- Wallet Service 的管理员权限。
- 业务数据库的读写权限。
- Transaction Builder 的控制权。

攻击者能否直接转走平台资产？

正确的架构应该是：

**不能。**

原因是：

1. Signing Platform 不信任 Wallet Service 的交易数据。
2. 签名平台独立解析交易。
3. Policy Engine 验证交易是否符合授权策略。
4. 审批系统验证审批是否有效。
5. MPC 节点独立验证签名授权。
6. HSM 保护参与方敏感密钥材料。
7. 最终签名只能针对经过授权的交易摘要生成。

但是这里有一个更深层的问题：

如果攻击者同时控制了交易解析器、Policy Engine、审批服务和足够数量的 MPC 参与方，那么仍然可能形成完整攻击链。

因此，真正的安全目标不是简单地增加服务数量，而是确保关键控制点具有独立的信任根。

# **九、建议的架构验收标准**

在真正投入生产前，我建议建立以下验收清单。

**生产安全验收清单**

0/29 已完成

**1. 钱包及地址安全**

BTC、ETH、SOL 地址派生测试通过

不同钱包安全域独立

地址分配幂等

充值地址与密钥版本可追溯

冷钱包在线系统无法直接访问

**2. MPC 与 HSM**

密钥生成仪式可审计

单个 MPC 参与方失陷不能独立签名

HSM 设备故障恢复通过

密钥分片备份与恢复演练通过

密钥轮换和分片刷新演练通过

签名随机数及预计算材料安全验证通过

**3. 签名安全**

签名前独立解析交易

审批摘要与签名摘要完全一致

签名授权不可重放

金额和地址篡改测试通过

恶意合约调用拦截通过

异常签名请求可以熔断

**4. 资金安全**

热钱包额度控制通过

归集 Gas Funding 通过

BTC UTXO 并发锁定通过

ETH Nonce 并发控制通过

SOL Blockhash 过期处理通过

链上资产与 Ledger 对账通过

**5. 高可用与恢复**

多节点区块扫描断点恢复通过

链重组处理通过

广播超时恢复通过

MPC 单节点故障演练通过

跨区域故障切换通过

全局紧急冻结演练通过

重置检查

# **十、最终推荐的技术架构**

把上面的设计收敛一下，我会选择以下技术方案：

| 模块                       | 推荐方案                    |
| ------------------------ | ----------------------- |
| Wallet Registry          | Java + MySQL            |
| Address Derivation       | HD Wallet + MPC 支持的派生协议 |
| Key Management           | 独立 KMS / HSM + MPC      |
| Signing Gateway          | Java / Go，独立安全域         |
| MPC Coordinator          | 专用 MPC 协议实现             |
| HSM Adapter              | 厂商 SDK / PKCS#11 等适配    |
| Policy Engine            | 独立策略执行服务                |
| Approval                 | 多人审批 + 强身份认证            |
| Transaction Builder      | BTC / EVM / SOL 独立实现    |
| Transaction Orchestrator | Java + Kafka            |
| Blockchain Scanner       | 多节点、多区域                 |
| Wallet Monitor           | Prometheus + 实时资产监控     |
| Reconciliation           | 独立核算与审计服务               |

## **10.1 核心架构关系**

## **最终系统模块关系**

**Deposit / Withdrawal / Consolidation**

业务资金操作

**Transaction Orchestrator**

统一交易生命周期管理

**Transaction Builder + Decoder**

BTC / EVM / SOL

**Signing Platform**

Policy Engine + Approval + Signing Gateway

**MPC**

联合签名

**HSM**

硬件密钥保护

**Broadcast + Confirmation**

广播、确认、交易核对

**Blockchain + Ledger Reconciliation**

链上资产与内部账务一致性

# **十一、我认为最值得提前确定的三个技术决策**

在真正进入代码设计前，还有三个问题需要明确。

**1. MPC 采用自研协议还是成熟实现？**

我的建议是：大型 CEX 不要从零实现 ECDSA / EdDSA 阈值签名协议。

应优先评估成熟的 MPC 实现，重点验证：

- secp256k1 ECDSA。
- Ed25519 阈值签名。
- 密钥生成 DKG。
- 密钥刷新和恢复。
- HSM 集成。
- 恶意参与方安全模型。
- 协议审计和实现成熟度。

**2. 钱包地址采用独立密钥还是 HD 派生？**

我的建议是：充值地址优先采用 HD 派生，但需要验证 MPC 方案是否支持安全的分层派生。BTC、ETH 和 SOL 应分别设计派生路径和密钥域。

**3. 热钱包是否采用自动签名？**

我的建议是：可以自动签名，但必须是受限的自动签名。

自动签名不等于业务服务可以直接调用 MPC。每笔交易都应该先经过独立 Policy Engine 的授权。

## **十二、下一步：建议从密钥架构进入源码级设计**

我建议我们接下来把整个钱包系统拆成三个连续的设计专题：

优先级 P0

**专题一：MPC + HSM 密钥基础设施**

重点研究 DKG、2-of-3、密钥分片、HD 派生、密钥刷新、HSM 接口、密钥恢复和 BTC/ETH/SOL 曲线兼容性。

优先级 P1

**专题二：Wallet Registry + 地址派生系统**

重点设计钱包域、钱包实例、地址分配、派生路径、用户地址映射、地址监控和密钥版本管理。

优先级 P2

**专题三：Signing Platform**

重点设计 Transaction Intent、Policy Engine、Approval、Signing Gateway、MPC Coordinator、HSM Adapter，以及三条链的具体签名实现。

参考标准和技术文档：

- [NIST SP 800-57 — 密钥管理](https://csrc.nist.gov/pubs/sp/800/57/pt1/r5/final?utm_source=chatgpt.com)
- [NIST FIPS 140-3 — 密码模块安全要求](https://csrc.nist.gov/pubs/fips/140-3/final?utm_source=chatgpt.com)
- [BIP-32 — HD Wallet](https://bitcoin.org/bip/32/?utm_source=chatgpt.com)
- [Solana Wallets & Signatures](https://solana.com/developers/docs/core/wallets?utm_source=chatgpt.com)
- [Solana Transactions](https://solana.com/developers/docs/core/transactions?utm_source=chatgpt.com)

**我的建议是先把专题一做透。** 因为对于一个完全自托管、拥有亿级用户的大型交易所，密钥架构一旦设计错误，后续钱包地址、充值归集、提币和资金调度都可能建立在错误的安全基础上。

尤其是 MPC + HSM 的具体组合方式，需要先确定协议、曲线、密钥派生与安全边界，再决定数据库和服务接口，而不是反过来。