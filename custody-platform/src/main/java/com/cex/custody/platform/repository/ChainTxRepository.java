package com.cex.custody.platform.repository;

import com.cex.custody.platform.domain.ChainTx;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 链上交易仓储。广播尝试与交易本体分开存放：
 * 交易可能被多次广播，但链上只有一个最终结果。
 */
public interface ChainTxRepository {

    void save(ChainTx.Transaction transaction);

    Optional<ChainTx.Transaction> find(String txHash);

    ChainTx.BroadcastAttempt recordAttempt(String txHash, String nodeResponse, String result);

    List<ChainTx.BroadcastAttempt> attempts(String txHash);

    List<ChainTx.Transaction> byStatus(String status);

    final class InMemory implements ChainTxRepository {
        private final Map<String, ChainTx.Transaction> transactions = new LinkedHashMap<>();
        private final Map<String, List<ChainTx.BroadcastAttempt>> attempts = new LinkedHashMap<>();
        private final AtomicLong attemptIds = new AtomicLong();

        @Override
        public synchronized void save(ChainTx.Transaction transaction) {
            transactions.put(transaction.txHash(), transaction);
        }

        @Override
        public synchronized Optional<ChainTx.Transaction> find(String txHash) {
            return Optional.ofNullable(transactions.get(txHash));
        }

        @Override
        public synchronized ChainTx.BroadcastAttempt recordAttempt(String txHash, String nodeResponse, String result) {
            ChainTx.BroadcastAttempt attempt = new ChainTx.BroadcastAttempt(
                    attemptIds.incrementAndGet(), txHash, nodeResponse, result, Instant.now());
            attempts.computeIfAbsent(txHash, k -> new ArrayList<>()).add(attempt);
            return attempt;
        }

        @Override
        public synchronized List<ChainTx.BroadcastAttempt> attempts(String txHash) {
            return List.copyOf(attempts.getOrDefault(txHash, List.of()));
        }

        @Override
        public synchronized List<ChainTx.Transaction> byStatus(String status) {
            List<ChainTx.Transaction> result = new ArrayList<>();
            for (ChainTx.Transaction transaction : transactions.values()) {
                if (transaction.status().equals(status)) {
                    result.add(transaction);
                }
            }
            return result;
        }
    }
}