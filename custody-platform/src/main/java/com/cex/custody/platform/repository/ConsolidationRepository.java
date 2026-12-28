package com.cex.custody.platform.repository;

import com.cex.custody.platform.domain.Consolidation;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 归集仓储。归集订单与提币订单互不影响，独立幂等。
 */
public interface ConsolidationRepository {

    void save(Consolidation consolidation);

    Optional<Consolidation> find(String consolidationNo);

    List<Consolidation> byStatus(String status);

    List<Consolidation> all();

    final class InMemory implements ConsolidationRepository {
        private final Map<String, Consolidation> orders = new LinkedHashMap<>();

        @Override
        public synchronized void save(Consolidation consolidation) {
            orders.put(consolidation.consolidationNo(), consolidation);
        }

        @Override
        public synchronized Optional<Consolidation> find(String consolidationNo) {
            return Optional.ofNullable(orders.get(consolidationNo));
        }

        @Override
        public synchronized List<Consolidation> byStatus(String status) {
            List<Consolidation> result = new ArrayList<>();
            for (Consolidation order : orders.values()) {
                if (order.status().equals(status)) {
                    result.add(order);
                }
            }
            return result;
        }

        @Override
        public synchronized List<Consolidation> all() {
            return List.copyOf(orders.values());
        }
    }
}