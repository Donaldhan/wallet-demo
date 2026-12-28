package com.cex.custody.platform.repository;

import com.cex.custody.core.StateMachines;
import com.cex.custody.platform.domain.Deposit;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 充值仓储。事件表以 (chain, txHash, eventIndex, assetCode) 为唯一键，
 * 这是「充值只入账一次」的第一道防线。
 */
public interface DepositRepository {

    boolean insertEvent(Deposit.Event event);

    Optional<Deposit.Event> findEvent(String chainCode, String txHash, int eventIndex, String assetCode);

    void saveOrder(Deposit.Order order);

    Optional<Deposit.Order> findOrder(String depositNo);

    Optional<Deposit.Order> findOrderByEvent(String chainCode, String txHash, int eventIndex, String assetCode);

    List<Deposit.Order> ordersByStatus(String status);

    List<Deposit.Order> allOrders();

    final class InMemory implements DepositRepository {
        private final Map<String, Deposit.Event> events = new LinkedHashMap<>();
        private final Map<String, Deposit.Order> orders = new LinkedHashMap<>();
        private final AtomicLong eventIds = new AtomicLong();

        private static String eventKey(String chain, String txHash, int index, String asset) {
            return chain + "|" + txHash + "|" + index + "|" + asset;
        }

        @Override
        public synchronized boolean insertEvent(Deposit.Event event) {
            String key = eventKey(event.chainCode(), event.txHash(), event.eventIndex(), event.assetCode());
            if (events.containsKey(key)) {
                return false;
            }
            events.put(key, new Deposit.Event(eventIds.incrementAndGet(), event.chainCode(), event.txHash(),
                    event.eventIndex(), event.fromAddress(), event.toAddress(), event.assetCode(),
                    event.contractAddress(), event.amount(), event.blockHeight(), event.blockHash(),
                    event.status()));
            return true;
        }

        @Override
        public synchronized Optional<Deposit.Event> findEvent(String chainCode, String txHash, int eventIndex,
                                                             String assetCode) {
            return Optional.ofNullable(events.get(eventKey(chainCode, txHash, eventIndex, assetCode)));
        }

        @Override
        public synchronized void saveOrder(Deposit.Order order) {
            orders.put(order.depositNo(), order);
        }

        @Override
        public synchronized Optional<Deposit.Order> findOrder(String depositNo) {
            return Optional.ofNullable(orders.get(depositNo));
        }

        @Override
        public synchronized Optional<Deposit.Order> findOrderByEvent(String chainCode, String txHash,
                                                                    int eventIndex, String assetCode) {
            return orders.values().stream()
                    .filter(o -> o.chainCode().equals(chainCode) && o.txHash().equals(txHash)
                            && o.eventIndex() == eventIndex && o.assetCode().equals(assetCode))
                    .findFirst();
        }

        @Override
        public synchronized List<Deposit.Order> ordersByStatus(String status) {
            List<Deposit.Order> result = new ArrayList<>();
            for (Deposit.Order order : orders.values()) {
                if (order.status().equals(status)) {
                    result.add(order);
                }
            }
            return result;
        }

        @Override
        public synchronized List<Deposit.Order> allOrders() {
            return List.copyOf(orders.values());
        }

        /** 便于演示：统计已入账订单 */
        public synchronized long creditedCount() {
            return orders.values().stream().filter(o -> StateMachines.CREDITED.equals(o.status())).count();
        }
    }
}