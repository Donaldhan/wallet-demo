package com.cex.custody.platform;

import com.cex.custody.chains.Base58;
import com.cex.custody.chains.ChainRegistry;
import com.cex.custody.chains.btc.BtcAdapter;
import com.cex.custody.chains.btc.BtcFeeEstimator;
import com.cex.custody.chains.evm.EvmAdapter;
import com.cex.custody.chains.rpc.ChainNodeFactory;
import com.cex.custody.chains.rpc.NodeConfig;
import com.cex.custody.chains.rpc.TokenAssets;
import com.cex.custody.chains.sol.SolAdapter;
import com.cex.custody.core.Chain;
import com.cex.custody.core.CustodyException;
import com.cex.custody.core.chain.ChainNode;
import com.cex.custody.core.chain.TransferRequest;
import com.cex.custody.core.chain.UtxoRef;
import com.cex.custody.platform.domain.ChainResource;
import com.cex.custody.platform.domain.ChainTx;
import com.cex.custody.platform.domain.Consolidation;
import com.cex.custody.platform.domain.Wallet;
import com.cex.custody.platform.domain.Withdrawal;
import com.cex.custody.platform.node.MockChainNode;
import com.cex.custody.platform.repository.ChainTxRepository;
import com.cex.custody.platform.repository.ConsolidationRepository;
import com.cex.custody.platform.repository.DepositRepository;
import com.cex.custody.platform.repository.LedgerRepository;
import com.cex.custody.platform.repository.OutboxRepository;
import com.cex.custody.platform.repository.WalletRepository;
import com.cex.custody.platform.repository.WithdrawalRepository;
import com.cex.custody.platform.service.ConsolidationService;
import com.cex.custody.platform.service.DepositService;
import com.cex.custody.platform.service.KeyService;
import com.cex.custody.platform.service.LedgerService;
import com.cex.custody.platform.service.PolicyEngine;
import com.cex.custody.platform.service.SigningService;
import com.cex.custody.platform.service.WithdrawalService;
import com.cex.custody.platform.worker.BroadcasterWorker;
import com.cex.custody.platform.worker.OutboxPublisherWorker;
import com.cex.custody.platform.worker.ScannerWorker;

import java.math.BigInteger;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * 托管平台装配体：把仓储、服务、节点、三个后台进程组装成可运行的整机。
 *
 * 默认全部使用内存实现 + 模拟节点，因此不需要任何外部依赖即可跑通全链路；
 * 传入 NodeConfig 且 mode=remote 时，对应链替换为真实节点实现，业务代码不动；
 * 切换到 MySQL/JDBC 只需替换 repository 实现，其余代码不动。
 */
public final class CustodyEngine {

    private final PlatformConfig config;
    private final Consumer<String> log;

    private final WalletRepository wallets = new WalletRepository.InMemory();
    private final LedgerRepository ledgerRepository = new LedgerRepository.InMemory();
    private final DepositRepository depositRepository = new DepositRepository.InMemory();
    private final WithdrawalRepository withdrawalRepository = new WithdrawalRepository.InMemory();
    private final ChainTxRepository chainTxRepository = new ChainTxRepository.InMemory();
    private final OutboxRepository outboxRepository = new OutboxRepository.InMemory();
    private final ConsolidationRepository consolidationRepository = new ConsolidationRepository.InMemory();

    private final ChainRegistry registry;
    private final Map<Chain, ChainNode> nodes = new EnumMap<>(Chain.class);
    /** 仅 mock 模式填充；真实节点模式下为空，mine/submitDeposit 不可用 */
    private final Map<Chain, MockChainNode> mocks = new EnumMap<>(Chain.class);

    private final LedgerService ledgerService = new LedgerService(ledgerRepository);
    private final KeyService keyService;
    private final PolicyEngine policy;
    private final SigningService signingService;
    private final DepositService depositService;
    private final WithdrawalService withdrawalService;
    private final ConsolidationService consolidationService;

    private final ScannerWorker scannerWorker;
    private final BroadcasterWorker broadcasterWorker;
    private final OutboxPublisherWorker outboxWorker;

    private final SecureRandom random = new SecureRandom();

    public CustodyEngine(PlatformConfig config, Consumer<String> log) {
        this(config, Map.of(), Map.of(), log);
    }

    /**
     * @param nodeConfigs 各链节点连接参数；缺省或 mode=mock 时使用本地模拟节点
     * @param tokenAssets 合约地址 / SPL mint 到资产编码的映射（chain_asset 配置）
     */
    public CustodyEngine(PlatformConfig config, Map<Chain, NodeConfig> nodeConfigs,
                         Map<String, String> tokenAssets, Consumer<String> log) {
        this.config = config;
        this.log = log;
        this.keyService = new KeyService(config.mpcThreshold(), config.mpcParticipants(),
                config.hsmPassphrase());
        this.policy = new PolicyEngine(config.withdrawalSingleMax(),
                config.withdrawalSingleMax().multiply(BigInteger.TEN));

        this.registry = new ChainRegistry();
        registry.register(new BtcAdapter(new BtcFeeEstimator(config.bitcoinFeeRate()),
                (txid, vout) -> wallets.utxoValue(txid, vout).orElse(null), false));
        registry.register(new EvmAdapter(config.evmChainId(), "ETH"));
        registry.register(new SolAdapter());

        TokenAssets assets = new TokenAssets(tokenAssets);
        for (Chain chain : Chain.values()) {
            NodeConfig nodeConfig = nodeConfigs.get(chain);
            if (nodeConfig != null && nodeConfig.isRemote()) {
                nodes.put(chain, ChainNodeFactory.remote(chain, nodeConfig, assets));
            } else {
                MockChainNode mock = new MockChainNode(chain, registry);
                nodes.put(chain, mock);
                mocks.put(chain, mock);
            }
        }

        this.signingService = new SigningService(registry, keyService, policy);
        this.depositService = new DepositService(depositRepository, ledgerService, outboxRepository,
                wallets, config);
        this.withdrawalService = new WithdrawalService(withdrawalRepository, ledgerService, policy,
                wallets, outboxRepository);
        this.consolidationService = new ConsolidationService(consolidationRepository, ledgerService);

        Map<String, BroadcasterWorker.BizSettler> settlers = new LinkedHashMap<>();
        settlers.put("WITHDRAWAL", (bizId, txHash) -> withdrawalService.complete(bizId, txHash));
        settlers.put("CONSOLIDATION", (bizId, txHash) -> consolidationService.confirm(bizId));

        Map<String, OutboxPublisherWorker.Handler> handlers = new LinkedHashMap<>();
        handlers.put("DEPOSIT_CREDITED", event -> log.accept(
                "[outbox] 充值入账事件 " + event.aggregateId() + " " + event.payload()));
        handlers.put("WITHDRAWAL_COMPLETED", event -> log.accept(
                "[outbox] 提币完成事件 " + event.aggregateId() + " " + event.payload()));

        this.scannerWorker = new ScannerWorker(nodes, depositService, wallets, config, log);
        this.broadcasterWorker = new BroadcasterWorker(nodes, chainTxRepository, config, settlers, log);
        this.outboxWorker = new OutboxPublisherWorker(outboxRepository, handlers, log);
    }

    // ------------------------------------------------------------ 钱包与地址

    public Wallet createPlatformWallet(Chain chain, String domainCode, String walletId) {
        String keySetId = "KS-" + walletId;
        byte[] publicKey = keyService.provision(chain, keySetId);
        String address = registry.get(chain).addressCodec().deriveFromPublicKey(publicKey);
        Wallet wallet = new Wallet(walletId, chain, domainCode, address, publicKey, keySetId, null, false);
        wallets.save(wallet);
        ledgerService.ensurePlatformAccounts(walletId, chain.code());
        return wallet;
    }

    public Wallet createDepositAddress(Chain chain, String userId) {
        String walletId = "W-DEP-" + chain.code() + "-" + userId;
        String keySetId = "KS-DEP-" + chain.code() + "-" + userId;
        byte[] publicKey = keyService.provision(chain, keySetId);
        String address = registry.get(chain).addressCodec().deriveFromPublicKey(publicKey);
        Wallet wallet = new Wallet(walletId, chain, "DOM-DEPOSIT", address, publicKey, keySetId, userId, true);
        wallets.save(wallet);
        ledgerService.ensureUserAccounts(userId, chain.code());
        ledgerService.ensurePlatformAccounts(walletId, chain.code());
        return wallet;
    }

    // ------------------------------------------------------------ 充值

    /** 模拟链上打款，返回交易哈希（下一次出块生效）；仅 mock 模式可用 */
    public String submitDeposit(Chain chain, String fromAddress, String toAddress, String assetCode,
                                String contractAddress, BigInteger amount) {
        return mock(chain).submitDeposit(fromAddress, toAddress, assetCode, contractAddress, amount);
    }

    // ------------------------------------------------------------ 提币

    public Withdrawal withdraw(String clientRequestId, String userId, Chain chain, String assetCode,
                               String hotWalletId, String toAddress, BigInteger amount, BigInteger fee) {
        Wallet hot = wallets.byId(hotWalletId)
                .orElseThrow(() -> new CustodyException("WALLET_NOT_FOUND", "热钱包不存在: " + hotWalletId));

        Withdrawal withdrawal = withdrawalService.create(clientRequestId, userId, hotWalletId, chain,
                assetCode, toAddress, amount, fee);
        if (!"FROZEN".equals(withdrawal.status())) {
            return withdrawal;
        }
        withdrawal = withdrawalService.approve(withdrawal.withdrawalNo());
        withdrawal = withdrawalService.settle(withdrawal.withdrawalNo());

        String contract = assetCode.equals(chain.code()) ? null : contractFor(chain, assetCode);
        TransferRequest request = buildTransfer(chain, hot, toAddress, withdrawal.payout(), assetCode,
                contract, 18);
        SigningService.SignedResult signed = signingService.sign(hotWalletId, hot.keySetId(), request,
                "WITHDRAWAL", withdrawal.withdrawalNo());

        withdrawal = withdrawalService.attachSigned(withdrawal.withdrawalNo(), request.nonce(),
                signed.txHash(), signed.rawTx());
        chainTxRepository.save(new ChainTx.Transaction(signed.txHash(), chain.code(), "WITHDRAWAL",
                withdrawal.withdrawalNo(), signed.rawTx(), ChainTx.PENDING, 0, null, 0));
        policy.recordSettled(chain, assetCode, amount);
        log.accept("[withdrawal] " + withdrawal.withdrawalNo() + " 已签名待广播 tx=" + signed.txHash());
        return withdrawal;
    }

    // ------------------------------------------------------------ 归集

    public Consolidation consolidate(Chain chain, String assetCode, String fromWalletId, String toWalletId,
                                     BigInteger amount, BigInteger fee) {
        Wallet from = wallets.byId(fromWalletId).orElseThrow(
                () -> new CustodyException("WALLET_NOT_FOUND", "归集来源钱包不存在: " + fromWalletId));
        Wallet to = wallets.byId(toWalletId).orElseThrow(
                () -> new CustodyException("WALLET_NOT_FOUND", "归集目标钱包不存在: " + toWalletId));

        boolean gasSufficient;
        if (assetCode.equals(chain.code())) {
            gasSufficient = true;
        } else {
            BigInteger nativeBalance = ledgerService.balance(
                    LedgerService.platformWallet(fromWalletId, chain.code()));
            gasSufficient = nativeBalance.signum() > 0;
        }

        Consolidation order = consolidationService.open(assetCode, fromWalletId, toWalletId,
                from.address(), to.address(), amount, fee, chain.code(), gasSufficient);
        if (!"READY_TO_SIGN".equals(order.status())) {
            log.accept("[consolidation] " + order.consolidationNo() + " 处于 " + order.status()
                    + "，需先补充 Gas");
            return order;
        }

        order = consolidationService.signing(order.consolidationNo());
        String contract = assetCode.equals(chain.code()) ? null : contractFor(chain, assetCode);
        TransferRequest request = buildTransfer(chain, from, to.address(), amount.subtract(fee), assetCode,
                contract, 18);
        SigningService.SignedResult signed = signingService.sign(fromWalletId, from.keySetId(), request,
                "CONSOLIDATION", order.consolidationNo());

        order = consolidationService.broadcast(order.consolidationNo(), signed.txHash());
        chainTxRepository.save(new ChainTx.Transaction(signed.txHash(), chain.code(), "CONSOLIDATION",
                order.consolidationNo(), signed.rawTx(), ChainTx.PENDING, 0, null, 0));
        log.accept("[consolidation] " + order.consolidationNo() + " 已签名待广播 tx=" + signed.txHash());
        return order;
    }

    // ------------------------------------------------------------ 后台进程

    public int scanOnce() {
        return scannerWorker.runOnce();
    }

    public int broadcastOnce() {
        return broadcasterWorker.runOnce();
    }

    public int publishOutboxOnce() {
        return outboxWorker.runOnce(50);
    }

    /** 出块：把内存池交易与待打包事件写入新区块；仅 mock 模式可用 */
    public MockChainNode.Block mine(Chain chain) {
        return mock(chain).mine();
    }

    private MockChainNode mock(Chain chain) {
        MockChainNode mock = mocks.get(chain);
        if (mock == null) {
            throw new CustodyException("NODE_NOT_MOCK",
                    "链 " + chain.code() + " 已接入真实节点，无法本地出块或注入交易");
        }
        return mock;
    }

    // ------------------------------------------------------------ 交易构建

    /**
     * 组装链无关的转账请求：EVM 需要 nonce，BTC 需要锁定 UTXO，SOL 需要 recent blockhash。
     * 三类链资源的生命周期完全不同，因此在这里分别处理而不是抽象成统一资源池。
     */
    public TransferRequest buildTransfer(Chain chain, Wallet from, String toAddress, BigInteger amount,
                                         String assetCode, String contractAddress, int decimals) {
        BigInteger feeLimit = config.feeLimit(chain);
        Long nonce = null;
        String blockhash = null;
        List<UtxoRef> utxos = List.of();

        switch (chain) {
            case ETH -> nonce = wallets.reserveNonce(from.address());
            case BTC -> utxos = lockUtxos(from.address(), amount, feeLimit);
            case SOL -> blockhash = randomBlockhash();
        }
        return new TransferRequest(chain, assetCode, from.address(), toAddress, amount, feeLimit,
                nonce, contractAddress, decimals, null, blockhash, utxos, from.publicKey());
    }

    private List<UtxoRef> lockUtxos(String address, BigInteger amount, BigInteger feeLimit) {
        int required = config.confirmations(Chain.BTC);
        long chainHeight = nodes.get(Chain.BTC).latestHeight();
        List<ChainResource.Utxo> available = wallets.utxos(address, "AVAILABLE", required, chainHeight);
        BigInteger target = amount.add(feeLimit);
        BigInteger sum = BigInteger.ZERO;
        List<UtxoRef> selected = new ArrayList<>();
        for (ChainResource.Utxo utxo : available) {
            if (!wallets.tryLockUtxo(utxo.txid(), utxo.vout(), "BTC-CONSOLIDATE")) {
                continue;
            }
            selected.add(new UtxoRef(utxo.txid(), utxo.vout(), utxo.amount(), utxo.address()));
            sum = sum.add(utxo.amount());
            if (sum.compareTo(target) >= 0) {
                return selected;
            }
        }
        throw new CustodyException("UTXO_INSUFFICIENT",
                "可用 UTXO 合计 " + sum + " 不足以覆盖 " + amount + " + 手续费上限 " + feeLimit);
    }

    private String randomBlockhash() {
        byte[] raw = new byte[32];
        random.nextBytes(raw);
        return Base58.encode(raw);
    }

    private static String contractFor(Chain chain, String assetCode) {
        return switch (chain) {
            case ETH -> switch (assetCode) {
                case "USDT" -> "0xdAC17F958D2ee523a2206206994597C13D831ec7";
                case "USDC" -> "0xA0b86991c6218b36c1d19D4a2e9Eb0cE3606eB48";
                default -> throw new CustodyException("ASSET_UNSUPPORTED", "ETH 不支持的资产: " + assetCode);
            };
            case SOL -> switch (assetCode) {
                case "USDT" -> "Es9vMFrzaCERmJfrF4H2FYD4KCoNkY11McCe8BenwNYB";
                case "USDC" -> "EPjFWdd5AufqSSqeM2qN1xzybapC8G4wEGGkZwyTDt1v";
                default -> throw new CustodyException("ASSET_UNSUPPORTED", "SOL 不支持的资产: " + assetCode);
            };
            default -> throw new CustodyException("ASSET_UNSUPPORTED", "该链不支持 Token 转账: " + chain);
        };
    }

    // ------------------------------------------------------------ 访问器

    public PlatformConfig config() {
        return config;
    }

    public ChainRegistry registry() {
        return registry;
    }

    public LedgerService ledger() {
        return ledgerService;
    }

    public PolicyEngine policy() {
        return policy;
    }

    public KeyService keys() {
        return keyService;
    }

    public DepositService deposits() {
        return depositService;
    }

    public WithdrawalService withdrawals() {
        return withdrawalService;
    }

    public ConsolidationService consolidations() {
        return consolidationService;
    }

    public SigningService signing() {
        return signingService;
    }

    public DepositRepository depositRepository() {
        return depositRepository;
    }

    public WithdrawalRepository withdrawalRepository() {
        return withdrawalRepository;
    }

    public ChainTxRepository chainTxRepository() {
        return chainTxRepository;
    }

    public OutboxRepository outboxRepository() {
        return outboxRepository;
    }

    public WalletRepository walletRepository() {
        return wallets;
    }

    public ChainNode node(Chain chain) {
        return nodes.get(chain);
    }

    /** 全量账本流水，用于对账与测试断言 */
    public List<com.cex.custody.platform.domain.Ledger.Transaction> ledgerTransactions() {
        return ledgerRepository.transactions();
    }
}