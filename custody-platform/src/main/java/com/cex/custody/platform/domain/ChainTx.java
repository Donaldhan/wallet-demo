package com.cex.custody.platform.domain;

import java.time.Instant;

/**
 * 链上交易域模型：交易本体 + 每次广播尝试。
 * 广播超时不等于失败，因此尝试记录必须独立留存，用于按哈希/Nonce 反查。
 */
public final class ChainTx {

    public static final String PENDING = "PENDING";
    public static final String BROADCAST = "BROADCAST";
    public static final String CONFIRMED = "CONFIRMED";
    public static final String FAILED = "FAILED";

    public record Transaction(String txHash, String chainCode, String bizType, String bizId,
                              byte[] raw, String status, int confirmations, String blockHash,
                              long lastCheckedHeight) {

        public Transaction withStatus(String nextStatus, int nextConfirmations) {
            return new Transaction(txHash, chainCode, bizType, bizId, raw, nextStatus,
                    nextConfirmations, blockHash, lastCheckedHeight);
        }

        public Transaction checked(long height, int nextConfirmations) {
            return new Transaction(txHash, chainCode, bizType, bizId, raw, status,
                    nextConfirmations, blockHash, height);
        }
    }

    public record BroadcastAttempt(long id, String txHash, String nodeResponse, String result, Instant at) {
    }
}