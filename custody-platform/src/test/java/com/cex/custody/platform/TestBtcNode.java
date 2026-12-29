package com.cex.custody.platform;

import com.cex.custody.core.chain.ChainNode;
import com.cex.custody.core.chain.ChainRpc;
import com.cex.custody.core.chain.ChainScanner;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * BTC 扫描用例的节点替身：可任意设置区块哈希与事件，用于模拟重组。
 * 只实现扫描相关能力，广播/余额直接抛错，避免用例误用。
 */
final class TestBtcNode implements ChainNode {

    private final Map<Long, String> hashes = new LinkedHashMap<>();
    private final Map<Long, List<ChainScanner.RawChainEvent>> blocks = new LinkedHashMap<>();
    private long height;

    TestBtcNode block(long blockHeight, String hash, List<ChainScanner.RawChainEvent> events) {
        hashes.put(blockHeight, hash);
        blocks.put(blockHeight, List.copyOf(events));
        height = Math.max(height, blockHeight);
        return this;
    }

    /** 重组：替换指定高度的哈希与事件，视为该高度起的新主链 */
    TestBtcNode reorg(long blockHeight, String hash, List<ChainScanner.RawChainEvent> events) {
        blocks.put(blockHeight, List.copyOf(events));
        hashes.put(blockHeight, hash);
        return this;
    }

    void shrinkTo(long blockHeight) {
        height = blockHeight;
    }

    @Override
    public long latestHeight() {
        return height;
    }

    @Override
    public String blockHash(long blockHeight) {
        String hash = hashes.get(blockHeight);
        if (hash == null) {
            throw new IllegalStateException("测试节点缺少区块: " + blockHeight);
        }
        return hash;
    }

    @Override
    public List<ChainScanner.RawChainEvent> scanBlock(long blockHeight) {
        return blocks.getOrDefault(blockHeight, List.of());
    }

    @Override
    public String broadcast(byte[] rawTx) {
        throw new UnsupportedOperationException("扫描用例不涉及广播");
    }

    @Override
    public int confirmations(String txHash) {
        return -1;
    }

    @Override
    public ChainRpc.TxStatus status(String txHash) {
        return ChainRpc.TxStatus.notFound(txHash);
    }

    @Override
    public BigInteger balance(String address, String contractAddress) {
        return BigInteger.ZERO;
    }

    static ChainScanner.RawChainEvent create(String txHash, int vout, String to,
                                             BigInteger amount, long height, String blockHash) {
        return new ChainScanner.RawChainEvent("BTC", txHash, vout, null, to, "BTC", null, amount,
                height, blockHash, "{}", ChainScanner.EventType.UTXO_CREATE, txHash + ":" + vout);
    }

    static ChainScanner.RawChainEvent spend(String txHash, int vin, String spentTxid, int spentVout,
                                            long height, String blockHash) {
        return new ChainScanner.RawChainEvent("BTC", txHash,
                ChainScanner.SPEND_EVENT_INDEX_OFFSET + vin, null, null, "BTC", null,
                BigInteger.ZERO, height, blockHash, "{}", ChainScanner.EventType.UTXO_SPEND,
                spentTxid + ":" + spentVout);
    }

    static List<ChainScanner.RawChainEvent> events(ChainScanner.RawChainEvent... items) {
        List<ChainScanner.RawChainEvent> list = new ArrayList<>();
        for (ChainScanner.RawChainEvent item : items) {
            list.add(item);
        }
        return list;
    }
}