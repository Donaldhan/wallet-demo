package com.cex.custody.platform.worker;

import com.cex.custody.platform.domain.OutboxEvent;
import com.cex.custody.platform.repository.OutboxRepository;

import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * Outbox 投递进程。
 *
 * 通过 claimBatch 模拟 SELECT ... FOR UPDATE SKIP LOCKED：
 * 多个实例并行运行时，同一条事件只会被一个实例取到。
 * 投递失败仅增加重试计数并释放占用，不会丢事件。
 */
public final class OutboxPublisherWorker {

    @FunctionalInterface
    public interface Handler {
        void handle(OutboxEvent event);
    }

    private final OutboxRepository outbox;
    private final Map<String, Handler> handlers;
    private final Consumer<String> log;

    public OutboxPublisherWorker(OutboxRepository outbox, Map<String, Handler> handlers,
                                 Consumer<String> log) {
        this.outbox = outbox;
        this.handlers = handlers;
        this.log = log;
    }

    public int runOnce(int batchSize) {
        List<OutboxEvent> batch = outbox.claimBatch(batchSize);
        int published = 0;
        for (OutboxEvent event : batch) {
            Handler handler = handlers.get(event.eventType());
            try {
                if (handler != null) {
                    handler.handle(event);
                }
                outbox.markPublished(event.id());
                published++;
            } catch (RuntimeException e) {
                outbox.markFailed(event.id());
                log.accept("[outbox] 投递失败 id=" + event.id() + " type=" + event.eventType()
                        + " reason=" + e.getMessage());
            }
        }
        if (published > 0) {
            log.accept("[outbox] 已投递 " + published + " 条事件");
        }
        return published;
    }

    public List<OutboxEvent> events() {
        return outbox.all();
    }
}