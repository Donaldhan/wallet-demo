package com.cex.custody.core.chain;

import java.math.BigInteger;
import java.util.List;

/**
 * 区块扫描器。扫描结果是链上事实，写入 deposit_event 后再由充值域决定是否入账。
 */
public interface ChainScanner {

    /**
     * eventIndex 编码约定：UTXO 链的 SPEND 事件从该偏移开始，
     * 避免与同一交易内 vout 序号冲突（唯一键含 eventIndex）。
     */
    int SPEND_EVENT_INDEX_OFFSET = 1_000_000;

    /**
     * 事件类型。账户模型链（EVM / SOL）只有 TRANSFER；
     * UTXO 链（BTC）拆成 CREATE / SPEND，来源与去向分别由 outpoint 与地址表达。
     */
    enum EventType {
        TRANSFER,
        UTXO_CREATE,
        UTXO_SPEND
    }

    /**
     * 链上原始事件。
     *
     * @param eventIndex 同一交易内的事件序号，与 txHash 组成幂等唯一键
     * @param assetCode  已按 chain_asset 配置解析出的业务资产编码
     * @param eventType  TRANSFER（账户模型）/ UTXO_CREATE / UTXO_SPEND
     * @param outpoint   UTXO 标识 txid:vout；CREATE 为自身，SPEND 为被花费的前序输出
     */
    record RawChainEvent(
            String chainCode,
            String txHash,
            int eventIndex,
            String fromAddress,
            String toAddress,
            String assetCode,
            String contractAddress,
            BigInteger amount,
            long blockHeight,
            String blockHash,
            String rawPayload,
            EventType eventType,
            String outpoint) {

        public RawChainEvent {
            eventType = eventType == null ? EventType.TRANSFER : eventType;
        }

        /** 兼容账户模型链与模拟节点：默认 TRANSFER、无 outpoint */
        public RawChainEvent(String chainCode, String txHash, int eventIndex, String fromAddress,
                             String toAddress, String assetCode, String contractAddress,
                             BigInteger amount, long blockHeight, String blockHash, String rawPayload) {
            this(chainCode, txHash, eventIndex, fromAddress, toAddress, assetCode, contractAddress,
                    amount, blockHeight, blockHash, rawPayload, EventType.TRANSFER, null);
        }

        public boolean utxoCreate() {
            return eventType == EventType.UTXO_CREATE;
        }

        public boolean utxoSpend() {
            return eventType == EventType.UTXO_SPEND;
        }
    }

    /** 扫描指定高度，返回该块内的转账事件（与充值地址无关，过滤由充值域完成） */
    List<RawChainEvent> scanBlock(long height);

    /** 节点最新高度 */
    long latestHeight();

    /** 区块哈希，用于重组检测 */
    String blockHash(long height);
}