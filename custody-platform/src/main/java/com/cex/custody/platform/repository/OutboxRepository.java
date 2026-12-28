package com.cex.custody.platform.repository;

import com.cex.custody.platform.domain.OutboxEvent;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Outbox 仓储。InMemory 版本用「标记取出」模拟 SELECT ... FOR UPDATE SKIP LOCKED，
 * 保证多个投递进程不会重复处理同一条事件。
 */
public interface OutboxRepository {

    OutboxEvent append(String eventType, String aggregateId, String payload);

    /** 取一批未投递事件并标记为处理中（对应 SKIP LOCKED 语义） */
    List<OutboxEvent> claimBatch(int limit);

    void markPublished(long id);

    void markFailed(long id);

    List<OutboxEvent> all();

    final class InMemory implements OutboxRepository {
        private final Map<Long, OutboxEvent> events = new LinkedHashMap<>();
        private final AtomicLong ids = new AtomicLong();
        private final Map<Long, Boolean> claimed = new LinkedHashMap<>();

        @Override
        public synchronized OutboxEvent append(String eventType, String aggregateId, String payload) {
            long id = ids.incrementAndGet();
            OutboxEvent event = new OutboxEvent(id, eventType, aggregateId, payload, false, 0, Instant.now());
            events.put(id, event);
            return event;
        }

        @Override
        public synchronized List<OutboxEvent> claimBatch(int limit) {
            List<OutboxEvent> batch = new ArrayList<>();
            for (OutboxEvent event : events.values()) {
                if (batch.size() >= limit) {
                    break;
                }
                if (!event.published() && !claimed.getOrDefault(event.id(), false)) {
                    claimed.put(event.id(), true);
                    batch.add(event);
                }
            }
            return batch;
        }

        @Override
        public synchronized void markPublished(long id) {
            OutboxEvent event = events.get(id);
            if (event != null) {
                events.put(id, event.markPublished());
                claimed.remove(id);
            }
        }

        @Override
        public synchronized void markFailed(long id) {
            OutboxEvent event = events.get(id);
            if (event != null) {
                events.put(id, event.retried());
                claimed.remove(id);
            }
        }

        @Override
        public synchronized List<OutboxEvent> all() {
            return List.copyOf(events.values());
        }
    }
}