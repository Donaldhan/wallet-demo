package com.cex.custody.core.chain;

import java.math.BigInteger;
import java.util.List;

/**
 * 区块扫描器。扫描结果是链上事实，写入 deposit_event 后再由充值域决定是否入账。
 */
public interface ChainScanner {

    /**
     * 链上原始事件。
     *
     * @param eventIndex 同一交易内的事件序号，与 txHash 组成幂等唯一键
     * @param assetCode  已按 chain_asset 配置解析出的业务资产编码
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
            String rawPayload) {
    }

    /** 扫描指定高度，返回该块内的转账事件（与充值地址无关，过滤由充值域完成） */
    List<RawChainEvent> scanBlock(long height);

    /** 节点最新高度 */
    long latestHeight();

    /** 区块哈希，用于重组检测 */
    String blockHash(long height);
}