package com.cex.custody.platform.repository;

import com.cex.custody.platform.domain.Withdrawal;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 提币仓储。withdrawal_no 与 client_request_id 双幂等键。
 * insert 用于创建（重复返回 false），save 用于状态推进（覆盖更新）。
 */
public interface WithdrawalRepository {

    /** @return false 表示单号或请求号重复（幂等命中） */
    boolean insert(Withdrawal withdrawal);

    void save(Withdrawal withdrawal);

    Optional<Withdrawal> find(String withdrawalNo);

    Optional<Withdrawal> findByClientRequestId(String clientRequestId);

    List<Withdrawal> byStatus(String status);

    List<Withdrawal> all();

    final class InMemory implements WithdrawalRepository {
        private final Map<String, Withdrawal> byNo = new LinkedHashMap<>();
        private final Map<String, String> byClientId = new LinkedHashMap<>();

        @Override
        public synchronized boolean insert(Withdrawal withdrawal) {
            if (byNo.containsKey(withdrawal.withdrawalNo())) {
                return false;
            }
            String existing = byClientId.get(withdrawal.clientRequestId());
            if (existing != null && !existing.equals(withdrawal.withdrawalNo())) {
                return false;
            }
            byNo.put(withdrawal.withdrawalNo(), withdrawal);
            byClientId.put(withdrawal.clientRequestId(), withdrawal.withdrawalNo());
            return true;
        }

        @Override
        public synchronized void save(Withdrawal withdrawal) {
            byNo.put(withdrawal.withdrawalNo(), withdrawal);
            byClientId.put(withdrawal.clientRequestId(), withdrawal.withdrawalNo());
        }

        @Override
        public synchronized Optional<Withdrawal> find(String withdrawalNo) {
            return Optional.ofNullable(byNo.get(withdrawalNo));
        }

        @Override
        public synchronized Optional<Withdrawal> findByClientRequestId(String clientRequestId) {
            return Optional.ofNullable(byClientId.get(clientRequestId)).map(byNo::get);
        }

        @Override
        public synchronized List<Withdrawal> byStatus(String status) {
            List<Withdrawal> result = new ArrayList<>();
            for (Withdrawal withdrawal : byNo.values()) {
                if (withdrawal.status().equals(status)) {
                    result.add(withdrawal);
                }
            }
            return result;
        }

        @Override
        public synchronized List<Withdrawal> all() {
            return List.copyOf(byNo.values());
        }
    }
}