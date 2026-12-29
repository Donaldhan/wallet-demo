package com.cex.custody.platform.worker;

import com.cex.custody.core.Chain;
import com.cex.custody.core.chain.ChainRpc;
import com.cex.custody.platform.PlatformConfig;
import com.cex.custody.platform.domain.ChainTx;
import com.cex.custody.core.chain.ChainNode;
import com.cex.custody.platform.repository.ChainTxRepository;

import java.util.Map;
import java.util.function.Consumer;

/**
 * 广播进程。
 *
 * 两个阶段：
 *   1. PENDING -> BROADCAST：真正调用节点广播，每次尝试都留痕
 *   2. BROADCAST -> CONFIRMED：轮询确认数，达到链配置确认数后通知业务完成
 *
 * 关键设计：广播超时/节点不认识交易时**不判定失败**，只记录尝试并保持 BROADCAST，
 * 由下一次轮询继续反查，避免「重试导致双花」或「误判失败后重复放款」。
 */
public final class BroadcasterWorker {

    /** 业务完成回调：bizType -> (bizId, txHash) */
    @FunctionalInterface
    public interface BizSettler {
        void settled(String bizId, String txHash);
    }

    private static final int MAX_NOT_FOUND_ATTEMPTS = 3;

    private final Map<Chain, ? extends ChainNode> nodes;
    private final ChainTxRepository chainTransactions;
    private final PlatformConfig config;
    private final Map<String, BizSettler> settlers;
    private final Consumer<String> log;

    public BroadcasterWorker(Map<Chain, ? extends ChainNode> nodes, ChainTxRepository chainTransactions,
                             PlatformConfig config, Map<String, BizSettler> settlers, Consumer<String> log) {
        this.nodes = nodes;
        this.chainTransactions = chainTransactions;
        this.config = config;
        this.settlers = settlers;
        this.log = log;
    }

    public int runOnce() {
        int actions = 0;
        for (ChainTx.Transaction transaction : chainTransactions.byStatus(ChainTx.PENDING)) {
            actions += broadcast(transaction);
        }
        for (ChainTx.Transaction transaction : chainTransactions.byStatus(ChainTx.BROADCAST)) {
            actions += poll(transaction);
        }
        return actions;
    }

    private int broadcast(ChainTx.Transaction transaction) {
        Chain chain = Chain.of(transaction.chainCode());
        ChainNode node = nodes.get(chain);
        if (node == null) {
            return 0;
        }
        try {
            String nodeHash = node.broadcast(transaction.raw());
            chainTransactions.recordAttempt(transaction.txHash(), nodeHash, "ACCEPTED");
            chainTransactions.save(transaction.withStatus(ChainTx.BROADCAST, 0));
            log.accept("[broadcaster] " + chain.code() + " 广播成功 " + nodeHash);
            return 1;
        } catch (RuntimeException e) {
            chainTransactions.recordAttempt(transaction.txHash(), e.getMessage(), "RETRYABLE");
            log.accept("[broadcaster] " + chain.code() + " 广播失败（保持待重试）: " + e.getMessage());
            return 0;
        }
    }

    private int poll(ChainTx.Transaction transaction) {
        Chain chain = Chain.of(transaction.chainCode());
        ChainNode node = nodes.get(chain);
        if (node == null) {
            return 0;
        }
        ChainRpc.TxStatus status;
        try {
            status = node.status(transaction.txHash());
        } catch (RuntimeException e) {
            // 节点暂时不可用 / 缺少 txindex：保持 BROADCAST，不能让单链故障中断整轮
            chainTransactions.recordAttempt(transaction.txHash(), e.getMessage(), "RPC_ERROR");
            log.accept("[broadcaster] " + chain.code() + " 查询状态失败（保持待确认）: " + e.getMessage());
            return 0;
        }
        if (status.reverted() || status.finality() == ChainRpc.Finality.FAILED) {
            // 已上链但执行失败：不能当作「未确认」无限轮询，也不能自动重发（可能双花）
            chainTransactions.save(transaction.withStatus(ChainTx.FAILED, status.confirmations()));
            log.accept("[broadcaster] " + chain.code() + " 交易上链执行失败(REVERTED/FAILED) "
                    + transaction.txHash() + "，需人工对账");
            return 0;
        }
        if (!status.found()) {
            long failures = chainTransactions.attempts(transaction.txHash()).stream()
                    .filter(a -> "NOT_FOUND".equals(a.result())).count();
            if (failures < MAX_NOT_FOUND_ATTEMPTS) {
                chainTransactions.recordAttempt(transaction.txHash(), "节点暂未检索到交易", "NOT_FOUND");
            }
            // 不判定失败：交易可能仍在传播中
            return 0;
        }
        int required = config.confirmations(chain);
        // 有协议级最终性的链（Solana）以 FINALIZED 为准，其余链（BTC/EVM/Mock）回退到确认数门控
        boolean settled = status.finality() != ChainRpc.Finality.UNKNOWN
                ? status.finality() == ChainRpc.Finality.FINALIZED
                : status.confirmations() >= required;
        if (settled) {
            chainTransactions.save(transaction.withStatus(ChainTx.CONFIRMED, status.confirmations()));
            BizSettler settler = settlers.get(transaction.bizType());
            if (settler != null) {
                settler.settled(transaction.bizId(), transaction.txHash());
            }
            log.accept("[broadcaster] " + chain.code() + " 交易已确认 "
                    + transaction.txHash() + " confirmations=" + status.confirmations()
                    + " finality=" + status.finality());
            return 1;
        }
        chainTransactions.save(transaction.checked(node.latestHeight(), status.confirmations()));
        return 0;
    }
}