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

    /**
     * 重组回滚：把产生高度 >= blockHeight 的订单置为失效。
     * 未入账置 ORPHANED；已入账置 NEEDS_RECONCILIATION（账本不自动冲正）。
     *
     * @return 受影响订单数
     */
    int markOrphanedAbove(String chainCode, long blockHeight);

    /**
     * 重组回滚：删除高度 >= blockHeight 的链上事件，允许重新扫描时再次入库。
     * 已入账订单（含已转人工对账）对应的事件必须保留，否则重扫会再次入库造成重复入账。
     */
    int deleteEventsAbove(String chainCode, long blockHeight);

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

        @Override
        public synchronized int markOrphanedAbove(String chainCode, long blockHeight) {
            int affected = 0;
            for (Map.Entry<String, Deposit.Order> entry : orders.entrySet()) {
                Deposit.Order order = entry.getValue();
                if (!order.chainCode().equals(chainCode)) {
                    continue;
                }
                Deposit.Event event = events.get(eventKey(order.chainCode(), order.txHash(),
                        order.eventIndex(), order.assetCode()));
                if (event == null || event.blockHeight() < blockHeight) {
                    continue;
                }
                if (StateMachines.CREDITED.equals(order.status())) {
                    // 已入账不自动冲正：转人工对账，避免链上回滚直接改写财务数据
                    entry.setValue(order.transit(StateMachines.NEEDS_RECONCILIATION));
                    affected++;
                } else if (StateMachines.DETECTED.equals(order.status())
                        || StateMachines.CONFIRMING.equals(order.status())
                        || StateMachines.CONFIRMED.equals(order.status())) {
                    entry.setValue(order.transit(StateMachines.ORPHANED));
                    affected++;
                }
            }
            return affected;
        }

        @Override
        public synchronized int deleteEventsAbove(String chainCode, long blockHeight) {
            int removed = 0;
            var iterator = events.entrySet().iterator();
            while (iterator.hasNext()) {
                Deposit.Event event = iterator.next().getValue();
                if (!event.chainCode().equals(chainCode) || event.blockHeight() < blockHeight) {
                    continue;
                }
                if (settled(event)) {
                    // 已入账事件保留：重扫时唯一键会拦住重复入库
                    continue;
                }
                iterator.remove();
                removed++;
            }
            return removed;
        }

        private boolean settled(Deposit.Event event) {
            for (Deposit.Order order : orders.values()) {
                if (order.chainCode().equals(event.chainCode()) && order.txHash().equals(event.txHash())
                        && order.eventIndex() == event.eventIndex()
                        && order.assetCode().equals(event.assetCode())) {
                    if (StateMachines.CREDITED.equals(order.status())
                            || StateMachines.NEEDS_RECONCILIATION.equals(order.status())) {
                        return true;
                    }
                }
            }
            return false;
        }

        /** 便于演示：统计已入账订单 */
        public synchronized long creditedCount() {
            return orders.values().stream().filter(o -> StateMachines.CREDITED.equals(o.status())).count();
        }
    }
}