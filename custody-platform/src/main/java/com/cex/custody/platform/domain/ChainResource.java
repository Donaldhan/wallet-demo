package com.cex.custody.platform.domain;

import com.cex.custody.core.StateMachines;

import java.math.BigInteger;

/**
 * 链资源域模型：BTC UTXO、EVM Nonce、SOL Blockhash 生命周期各不相同，不合并建模。
 */
public final class ChainResource {

    /** UTXO 状态：AVAILABLE / LOCKED / SPENT */
    public record Utxo(String txid, int vout, String address, String assetCode, BigInteger amount,
                       int confirmations, String status, String lockedBy, long blockHeight) {

        /** 兼容旧调用：未记录产生高度时按 0 处理，确认数回落到快照值 */
        public Utxo(String txid, int vout, String address, String assetCode, BigInteger amount,
                    int confirmations, String status, String lockedBy) {
            this(txid, vout, address, assetCode, amount, confirmations, status, lockedBy, 0L);
        }

        public Utxo locked(String bizId) {
            if (!"AVAILABLE".equals(status)) {
                throw new IllegalStateException("UTXO 不可锁定: " + txid + ":" + vout + " status=" + status);
            }
            return new Utxo(txid, vout, address, assetCode, amount, confirmations, "LOCKED", bizId,
                    blockHeight);
        }

        public Utxo spent() {
            return new Utxo(txid, vout, address, assetCode, amount, confirmations, "SPENT", lockedBy,
                    blockHeight);
        }

        /** 发生重组时，产生高度在分叉点之后的 UTXO 直接作废 */
        public Utxo invalidated() {
            return new Utxo(txid, vout, address, assetCode, amount, confirmations, "INVALIDATED",
                    lockedBy, blockHeight);
        }

        /** 以当前链高度实时计算确认数，避免入库快照过期 */
        public int confirmationsAt(long chainHeight) {
            if (blockHeight <= 0) {
                return confirmations;
            }
            return (int) Math.max(0, chainHeight - blockHeight + 1);
        }
    }

    /** 扫描游标：只管扫到哪，与入账状态解耦 */
    public record ScanCheckpoint(String chainCode, long lastHeight, String lastBlockHash) {
        public ScanCheckpoint advance(long height, String blockHash) {
            return new ScanCheckpoint(chainCode, height, blockHash);
        }
    }

    /** EVM Nonce 分配记录 */
    public record NonceAllocation(String address, long nonce, String bizId, String status) {
        public static final String ALLOCATED = "ALLOCATED";
        public static final String USED = "USED";
    }

    /** SOL blockhash 有效期管理 */
    public record BlockhashLease(String address, String blockhash, long slot, long expiresAtMillis) {
        public boolean expired(long nowMillis) {
            return nowMillis >= expiresAtMillis;
        }
    }

    /** 授权：一次性，绑定摘要 + 钱包 + 有效期 */
    public record Authorization(String authorizationId, String walletId, String transactionDigest,
                                String policyVersion, long expiresAtMillis, boolean used) {
        public boolean usable(String digest, String wallet, long nowMillis) {
            return !used && transactionDigest.equals(digest) && walletId.equals(wallet) && nowMillis < expiresAtMillis;
        }
    }
}