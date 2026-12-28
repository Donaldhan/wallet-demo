package com.cex.custody.platform.domain;

import java.time.Instant;

/**
 * 事务性 Outbox：与业务写在同一事务内落库，再由独立进程投递，
 * 保证「业务成功 => 事件一定被投递」。
 */
public record OutboxEvent(long id, String eventType, String aggregateId, String payload,
                          boolean published, int attempts, Instant createdAt) {

    public OutboxEvent markPublished() {
        return new OutboxEvent(id, eventType, aggregateId, payload, true, attempts, createdAt);
    }

    public OutboxEvent retried() {
        return new OutboxEvent(id, eventType, aggregateId, payload, false, attempts + 1, createdAt);
    }
}