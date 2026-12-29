package com.cex.custody.core.chain;

import java.math.BigInteger;

/**
 * 链节点 RPC。只暴露广播、确认数、余额、高度四类能力，
 * 业务层不得直接依赖具体节点实现。
 */
public interface ChainRpc {

    /**
     * 交易最终性。
     *
     * UNKNOWN 表示该链不提供协议级最终性语义（BTC / EVM / 模拟节点），
     * 业务层回退到确认数门控；Solana 直接用 processed / confirmed / finalized 表达。
     */
    enum Finality {
        UNKNOWN,
        PROCESSED,
        CONFIRMED,
        FINALIZED,
        FAILED
    }

    /**
     * 交易状态。
     *
     * @param reverted 交易已上链但执行失败（EVM status=0x0、Solana err!=null）
     * @param finality 协议级最终性；UNKNOWN 时以 confirmations 为准
     */
    record TxStatus(String txHash, boolean found, int confirmations, String blockHash, long blockHeight,
                    boolean reverted, Finality finality) {

        public TxStatus {
            finality = finality == null ? Finality.UNKNOWN : finality;
        }

        public TxStatus(String txHash, boolean found, int confirmations, String blockHash,
                        long blockHeight, boolean reverted) {
            this(txHash, found, confirmations, blockHash, blockHeight, reverted, Finality.UNKNOWN);
        }

        public TxStatus(String txHash, boolean found, int confirmations, String blockHash,
                        long blockHeight) {
            this(txHash, found, confirmations, blockHash, blockHeight, false, Finality.UNKNOWN);
        }

        public static TxStatus notFound(String txHash) {
            return new TxStatus(txHash, false, 0, null, 0, false, Finality.UNKNOWN);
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