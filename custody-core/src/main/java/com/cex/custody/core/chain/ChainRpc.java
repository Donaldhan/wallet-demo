package com.cex.custody.core.chain;

import java.math.BigInteger;

/**
 * 链节点 RPC。只暴露广播、确认数、余额、高度四类能力，
 * 业务层不得直接依赖具体节点实现。
 */
public interface ChainRpc {

    /**
     * 交易状态。
     *
     * @param reverted 交易已上链但执行失败（EVM status=0x0、Solana err!=null）。
     *                 与「未找到」「未确认」是三种不同语义，业务层必须区分处理。
     */
    record TxStatus(String txHash, boolean found, int confirmations, String blockHash, long blockHeight,
                    boolean reverted) {

        public TxStatus(String txHash, boolean found, int confirmations, String blockHash, long blockHeight) {
            this(txHash, found, confirmations, blockHash, blockHeight, false);
        }

        public static TxStatus notFound(String txHash) {
            return new TxStatus(txHash, false, 0, null, 0, false);
        }
    }

    /** 广播原始交易，返回节点返回的交易哈希（可能与本地计算不同，以本地计算为准做校验） */
    String broadcast(byte[] rawTx);

    /** 查询确认数：0=已进内存池未确认，-1=节点不认识该交易 */
    int confirmations(String txHash);

    TxStatus status(String txHash);

    /** 地址余额；contractAddress 为空表示原生币 */
    BigInteger balance(String address, String contractAddress);

    /** 当前最新区块高度 */
    long latestHeight();
}