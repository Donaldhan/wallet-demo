package com.cex.custody.platform.repository;

import com.cex.custody.core.Chain;
import com.cex.custody.platform.domain.ChainResource;
import com.cex.custody.platform.domain.Wallet;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 钱包与链资源仓储。UTXO 提供 CAS 锁定，Nonce 提供单调分配，
 * 两者都是并发正确性的关键，因此在内存实现里用 synchronized 保证原子性。
 */
public interface WalletRepository {

    void save(Wallet wallet);

    Optional<Wallet> byId(String walletId);

    Optional<Wallet> byAddress(Chain chain, String address);

    List<Wallet> byDomain(Chain chain, String domainCode);

    void addUtxo(ChainResource.Utxo utxo);

    /** 按地址查询可用 UTXO，确认数以当前链高度实时计算 */
    List<ChainResource.Utxo> utxos(String address, String status, int minConfirmations, long chainHeight);

    java.util.Optional<ChainResource.Utxo> utxo(String txid, int vout);

    /** CAS 锁定：只有 AVAILABLE 才能被锁定，已锁定/已花费返回 false */
    boolean tryLockUtxo(String txid, int vout, String bizId);

    void markUtxoSpent(String txid, int vout);

    /** 重组回滚：作废产生高度 >= fromHeight 的 UTXO，返回受影响数量 */
    int rollbackUtxos(long fromHeight);

    /** 供 BTC 解码器重算 BIP-143 摘要时查询前序输出金额 */
    java.util.Optional<BigInteger> utxoValue(String txid, int vout);

    Optional<ChainResource.ScanCheckpoint> checkpoint(String chainCode);

    void advanceCheckpoint(String chainCode, long height, String blockHash);

    /** 重组回滚：把游标退回到指定高度（只能后退，前进仍走 advanceCheckpoint） */
    void rewindCheckpoint(String chainCode, long height);

    /** 单调分配 nonce，重复调用绝不返回同一值 */
    long reserveNonce(String address);

    void markNonceUsed(String address, long nonce, String bizId);

    long nonceCursor(String address);

    final class InMemory implements WalletRepository {
        private final Map<String, Wallet> wallets = new LinkedHashMap<>();
        private final Map<String, ChainResource.Utxo> utxos = new LinkedHashMap<>();
        private final Map<String, ChainResource.ScanCheckpoint> checkpoints = new LinkedHashMap<>();
        private final Map<String, AtomicLong> nonceCursors = new LinkedHashMap<>();
        private final Map<String, Set<Long>> usedNonces = new LinkedHashMap<>();

        @Override
        public synchronized void save(Wallet wallet) {
            wallets.put(wallet.walletId(), wallet);
        }

        @Override
        public synchronized Optional<Wallet> byId(String walletId) {
            return Optional.ofNullable(wallets.get(walletId));
        }

        @Override
        public synchronized Optional<Wallet> byAddress(Chain chain, String address) {
            for (Wallet wallet : wallets.values()) {
                if (wallet.chain() == chain && wallet.address().equals(address)) {
                    return Optional.of(wallet);
                }
            }
            return Optional.empty();
        }

        @Override
        public synchronized List<Wallet> byDomain(Chain chain, String domainCode) {
            List<Wallet> result = new ArrayList<>();
            for (Wallet wallet : wallets.values()) {
                if (wallet.chain() == chain && wallet.domainCode().equals(domainCode)) {
                    result.add(wallet);
                }
            }
            return result;
        }

        @Override
        public synchronized void addUtxo(ChainResource.Utxo utxo) {
            utxos.putIfAbsent(key(utxo.txid(), utxo.vout()), utxo);
        }

        @Override
        public synchronized List<ChainResource.Utxo> utxos(String address, String status,
                                                           int minConfirmations, long chainHeight) {
            List<ChainResource.Utxo> result = new ArrayList<>();
            for (ChainResource.Utxo utxo : utxos.values()) {
                if (!utxo.address().equals(address)) {
                    continue;
                }
                if (status != null && !status.equals(utxo.status())) {
                    continue;
                }
                if (utxo.confirmationsAt(chainHeight) < minConfirmations) {
                    continue;
                }
                result.add(utxo);
            }
            return result;
        }

        @Override
        public synchronized java.util.Optional<ChainResource.Utxo> utxo(String txid, int vout) {
            return java.util.Optional.ofNullable(utxos.get(key(txid, vout)));
        }

        @Override
        public synchronized int rollbackUtxos(long fromHeight) {
            int removed = 0;
            var iterator = utxos.entrySet().iterator();
            while (iterator.hasNext()) {
                ChainResource.Utxo utxo = iterator.next().getValue();
                if (utxo.blockHeight() >= fromHeight) {
                    iterator.remove();
                    removed++;
                }
            }
            return removed;
        }

        @Override
        public synchronized boolean tryLockUtxo(String txid, int vout, String bizId) {
            ChainResource.Utxo utxo = utxos.get(key(txid, vout));
            if (utxo == null || !"AVAILABLE".equals(utxo.status())) {
                return false;
            }
            utxos.put(key(txid, vout), utxo.locked(bizId));
            return true;
        }

        @Override
        public synchronized void markUtxoSpent(String txid, int vout) {
            ChainResource.Utxo utxo = utxos.get(key(txid, vout));
            if (utxo != null) {
                utxos.put(key(txid, vout), utxo.spent());
            }
        }

        @Override
        public synchronized java.util.Optional<BigInteger> utxoValue(String txid, int vout) {
            ChainResource.Utxo utxo = utxos.get(key(txid, vout));
            return utxo == null ? java.util.Optional.empty() : java.util.Optional.of(utxo.amount());
        }

        @Override
        public synchronized Optional<ChainResource.ScanCheckpoint> checkpoint(String chainCode) {
            return Optional.ofNullable(checkpoints.get(chainCode));
        }

        @Override
        public synchronized void advanceCheckpoint(String chainCode, long height, String blockHash) {
            ChainResource.ScanCheckpoint current = checkpoints.get(chainCode);
            if (current != null && height <= current.lastHeight()) {
                // 游标只能前进：重复扫描幂等
                return;
            }
            checkpoints.put(chainCode, new ChainResource.ScanCheckpoint(chainCode, height, blockHash));
        }

        @Override
        public synchronized void rewindCheckpoint(String chainCode, long height) {
            ChainResource.ScanCheckpoint current = checkpoints.get(chainCode);
            if (current == null || height >= current.lastHeight()) {
                // 只能后退；没有游标或目标高度更高时不动作
                return;
            }
            checkpoints.put(chainCode, new ChainResource.ScanCheckpoint(chainCode, height, null));
        }

        @Override
        public synchronized long reserveNonce(String address) {
            AtomicLong cursor = nonceCursors.computeIfAbsent(address, k -> new AtomicLong());
            long nonce = cursor.getAndIncrement();
            usedNonces.computeIfAbsent(address, k -> new LinkedHashSet<>()).add(nonce);
            return nonce;
        }

        @Override
        public synchronized void markNonceUsed(String address, long nonce, String bizId) {
            usedNonces.computeIfAbsent(address, k -> new LinkedHashSet<>()).add(nonce);
        }

        @Override
        public synchronized long nonceCursor(String address) {
            AtomicLong cursor = nonceCursors.get(address);
            return cursor == null ? 0L : cursor.get();
        }

        public synchronized int utxoCount() {
            return utxos.size();
        }

        private static String key(String txid, int vout) {
            return txid + ":" + vout;
        }

        /** BTC 找零等外部入账时补录 UTXO */
        public synchronized void addUtxo(String txid, int vout, String address, String assetCode,
                                         BigInteger amount, int confirmations) {
            addUtxo(new ChainResource.Utxo(txid, vout, address, assetCode, amount, confirmations,
                    "AVAILABLE", null));
        }
    }
}