package com.cex.custody.platform.node;

import com.cex.custody.chains.ChainRegistry;
import com.cex.custody.core.Chain;
import com.cex.custody.core.CustodyException;
import com.cex.custody.core.chain.ChainNode;
import com.cex.custody.core.chain.ChainScanner;
import com.cex.custody.core.chain.ChainAdapter;
import com.cex.custody.core.chain.DecodedTx;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 本地模拟节点：实现广播、确认数查询、区块扫描。
 *
 * 用途：让扫描器 / 广播器 / Outbox 三个进程可以在没有任何外部依赖的情况下跑通。
 * 行为约定（与真实节点对齐）：
 *   - broadcast 立即返回交易哈希，交易进入内存池
 *   - mine 出块后交易获得 1 个确认，确认数随出块递增
 *   - 节点不认识某交易时 confirmations 返回 -1
 */
public final class MockChainNode implements ChainNode {

    public record Block(long height, String hash, List<ChainScanner.RawChainEvent> events) {
    }

    private final Chain chain;
    private final ChainRegistry registry;
    private final List<Block> blocks = new ArrayList<>();
    private final List<ChainScanner.RawChainEvent> pending = new ArrayList<>();
    private final Map<String, Long> mempoolHeight = new LinkedHashMap<>();
    private final Map<String, byte[]> mempoolRaw = new LinkedHashMap<>();
    private final Map<String, BigInteger> balances = new LinkedHashMap<>();
    private final AtomicLong txSeq = new AtomicLong();
    private long height;

    public MockChainNode(Chain chain, ChainRegistry registry) {
        this.chain = chain;
        this.registry = registry;
        mine();
    }

    public Chain chain() {
        return chain;
    }

    /** 出块：把内存池中的交易与待打包事件写入新区块 */
    public synchronized Block mine() {
        height++;
        List<ChainScanner.RawChainEvent> included = new ArrayList<>(pending);
        pending.clear();
        for (Map.Entry<String, byte[]> entry : mempoolRaw.entrySet()) {
            mempoolHeight.put(entry.getKey(), height);
            applyBalanceEffects(entry.getValue());
        }
        mempoolRaw.clear();
        String hash = "0x" + com.cex.custody.core.Hashing.sha256Hex(
                (chain.code() + ":" + height + ":" + included.size())
                        .getBytes(java.nio.charset.StandardCharsets.UTF_8));
        Block block = new Block(height, hash, List.copyOf(included));
        blocks.add(block);
        return block;
    }

    /** 构造一笔「链上收款」，下一次出块时生效 */
    public synchronized String submitDeposit(String fromAddress, String toAddress, String assetCode,
                                             String contractAddress, BigInteger amount) {
        String txHash = "0x" + com.cex.custody.core.Hashing.sha256Hex(
                (chain.code() + ":deposit:" + txSeq.incrementAndGet() + ":" + toAddress + ":" + amount)
                        .getBytes(java.nio.charset.StandardCharsets.UTF_8));
        pending.add(new ChainScanner.RawChainEvent(chain.code(), txHash, 0, fromAddress, toAddress,
                assetCode, contractAddress, amount, height + 1, null, "mock-deposit"));
        return txHash;
    }

    @Override
    public synchronized String broadcast(byte[] rawTx) {
        ChainAdapter adapter = registry.get(chain);
        DecodedTx decoded = adapter.txDecoder().decodeSigned(rawTx);
        if (!decoded.signatureValid()) {
            throw new CustodyException("BROADCAST_REJECTED", "节点拒绝：交易签名无效");
        }
        mempoolRaw.put(decoded.txHash(), rawTx);
        return decoded.txHash();
    }

    @Override
    public synchronized int confirmations(String txHash) {
        Long minedAt = mempoolHeight.get(txHash);
        if (minedAt == null) {
            return mempoolRaw.containsKey(txHash) ? 0 : -1;
        }
        return (int) (height - minedAt + 1);
    }

    @Override
    public synchronized TxStatus status(String txHash) {
        int confirmations = confirmations(txHash);
        if (confirmations < 0) {
            return TxStatus.notFound(txHash);
        }
        Long minedAt = mempoolHeight.get(txHash);
        String blockHash = minedAt == null ? null : blocks.get((int) (minedAt - 1)).hash();
        return new TxStatus(txHash, true, confirmations, blockHash, height);
    }

    @Override
    public synchronized BigInteger balance(String address, String contractAddress) {
        return balances.getOrDefault(key(address, contractAddress), BigInteger.ZERO);
    }

    @Override
    public synchronized long latestHeight() {
        return height;
    }

    @Override
    public synchronized List<ChainScanner.RawChainEvent> scanBlock(long blockHeight) {
        if (blockHeight < 1 || blockHeight > height) {
            return List.of();
        }
        return blocks.get((int) (blockHeight - 1)).events();
    }

    @Override
    public synchronized String blockHash(long blockHeight) {
        if (blockHeight < 1 || blockHeight > height) {
            throw new CustodyException("BLOCK_NOT_FOUND", "区块不存在: " + blockHeight);
        }
        return blocks.get((int) (blockHeight - 1)).hash();
    }

    public synchronized int pendingCount() {
        return pending.size() + mempoolRaw.size();
    }

    private void applyBalanceEffects(byte[] rawTx) {
        try {
            DecodedTx decoded = registry.get(chain).txDecoder().decodeSigned(rawTx);
            String asset = decoded.contractAddress();
            balances.merge(key(decoded.fromAddress(), asset), decoded.amount().negate(), BigInteger::add);
            balances.merge(key(decoded.toAddress(), asset), decoded.amount(), BigInteger::add);
        } catch (RuntimeException ignored) {
            // 余额只是模拟视图，解析失败不影响确认数语义
        }
    }

    private static String key(String address, String contract) {
        return (address == null ? "" : address) + "#" + (contract == null ? "NATIVE" : contract);
    }
}