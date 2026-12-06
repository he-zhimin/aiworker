package com.aiworker.channel.web;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import com.aiworker.channel.web.repository.ChatEventEntity;
import com.aiworker.channel.web.repository.ChatEventMapper;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Optional persistence for replayable SSE events, so a reconnect can recover a
 * run that was served by a different node (no sticky session) or that has aged
 * out of the in-memory 5-minute window.
 *
 * <p><b>Off by default.</b> Single-instance deployments keep the in-memory
 * buffer only; set {@code aiworker.stream.event-store.enabled=true} when the
 * load balancer cannot pin {@code conversationId} to one node.
 *
 * <p><b>Never on the hot path.</b> {@link #append} only offers to a bounded
 * queue; a single virtual-thread writer drains it in batches. A DB outage or a
 * backed-up writer drops events (counted, rate-limited log) rather than
 * stalling token streaming — the in-memory buffer still serves reconnects on
 * the originating node.
 *
 * <p>Only events that already enter the replay buffer are persisted
 * (heartbeats, progress snapshots and chunk-skipped events are not). The
 * {@code seq} column is the SSE {@code id:}, so replay across nodes is a plain
 * {@code seq > lastEventId} scan.
 */
@Slf4j
@Component
public class ChatEventStore {

    /** Bounded backlog; older events are dropped rather than growing the heap. */
    private static final int QUEUE_CAPACITY = 50_000;

    /** Package-private test seams. */
    boolean enabled;
    boolean autoStartWriter = true;
    long retentionHours;
    int batchSize;

    private final ChatEventMapper mapper;
    private final LinkedBlockingQueue<ChatEventEntity> queue = new LinkedBlockingQueue<>(QUEUE_CAPACITY);
    private final AtomicBoolean writerStarted = new AtomicBoolean(false);
    private final AtomicLong dropped = new AtomicLong();
    private final AtomicLong persistFailures = new AtomicLong();
    private volatile Thread writer;
    private volatile boolean stopping;

    @Autowired
    public ChatEventStore(ObjectProvider<ChatEventMapper> mapperProvider,
                          @Value("${aiworker.stream.event-store.enabled:false}") boolean enabled,
                          @Value("${aiworker.stream.event-store.retention-hours:24}") long retentionHours,
                          @Value("${aiworker.stream.event-store.batch-size:256}") int batchSize) {
        this(mapperProvider.getIfAvailable(), enabled, retentionHours, batchSize);
    }

    /** Test / manual wiring. */
    ChatEventStore(ChatEventMapper mapper, boolean enabled, long retentionHours, int batchSize) {
        this.mapper = mapper;
        this.enabled = enabled && mapper != null;
        this.retentionHours = Math.max(1, retentionHours);
        this.batchSize = Math.max(1, batchSize);
        if (enabled && mapper == null) {
            log.warn("[chat-event-store] enabled but no mapper available; event persistence disabled");
        }
    }

    public boolean isEnabled() {
        return enabled && !stopping;
    }

    /**
     * Queue an event for persistence. No-op when disabled, and fail-open on a
     * full queue.
     */
    public void append(String conversationId, long seq, String eventName, String json) {
        if (!isEnabled() || conversationId == null || eventName == null) {
            return;
        }
        ChatEventEntity row = new ChatEventEntity();
        row.setConversationId(conversationId);
        row.setSeq(seq);
        row.setEventName(eventName);
        row.setPayload(json == null ? "{}" : json);
        row.setCreatedAt(LocalDateTime.now());
        if (!queue.offer(row)) {
            long n = dropped.incrementAndGet();
            if ((n & 0xFF) == 1) {
                log.warn("[chat-event-store] Backlog full ({} rows dropped so far); event {} for {} not persisted",
                        n, eventName, conversationId);
            }
            return;
        }
        if (autoStartWriter) {
            ensureWriter();
        }
    }

    /** Events with {@code seq > afterSeq}, oldest first. */
    public List<StoredEvent> loadAfter(String conversationId, long afterSeq, int limit) {
        if (!enabled || mapper == null || conversationId == null) {
            return List.of();
        }
        int capped = Math.max(1, Math.min(limit, 5000));
        try {
            List<ChatEventEntity> rows = mapper.selectList(new LambdaQueryWrapper<ChatEventEntity>()
                    .eq(ChatEventEntity::getConversationId, conversationId)
                    .gt(ChatEventEntity::getSeq, afterSeq)
                    .orderByAsc(ChatEventEntity::getSeq)
                    .last("LIMIT " + capped));
            List<StoredEvent> out = new ArrayList<>(rows.size());
            for (ChatEventEntity row : rows) {
                out.add(new StoredEvent(row.getSeq(), row.getEventName(), row.getPayload()));
            }
            return out;
        } catch (Exception e) {
            log.warn("[chat-event-store] Load failed for {} after seq {}: {}",
                    conversationId, afterSeq, e.getMessage());
            return List.of();
        }
    }

    /** One-shot drain of the queue. Visible for shutdown and tests. */
    int flush() {
        if (mapper == null) return 0;
        int persisted = 0;
        List<ChatEventEntity> batch = new ArrayList<>(batchSize);
        queue.drainTo(batch, batchSize);
        for (ChatEventEntity row : batch) {
            try {
                mapper.insert(row);
                persisted++;
            } catch (Exception e) {
                long n = persistFailures.incrementAndGet();
                if ((n & 0xFF) == 1) {
                    log.warn("[chat-event-store] Insert failed ({} failures so far, conversation={}): {}",
                            n, row.getConversationId(), e.getMessage());
                }
            }
        }
        return persisted;
    }

    /**
     * Retention cleanup. Runs hourly; disabled deployments short-circuit.
     */
    @Scheduled(fixedDelayString = "${aiworker.stream.event-store.cleanup-interval-ms:3600000}",
            initialDelayString = "${aiworker.stream.event-store.cleanup-interval-ms:3600000}")
    public void cleanupExpired() {
        if (!enabled || mapper == null) return;
        LocalDateTime cutoff = LocalDateTime.now().minus(Duration.ofHours(retentionHours));
        try {
            int deleted = mapper.delete(new LambdaQueryWrapper<ChatEventEntity>()
                    .lt(ChatEventEntity::getCreatedAt, cutoff));
            if (deleted > 0) {
                log.info("[chat-event-store] Cleaned {} events older than {}", deleted, cutoff);
            }
        } catch (Exception e) {
            log.warn("[chat-event-store] Cleanup failed: {}", e.getMessage());
        }
    }

    @PreDestroy
    public void shutdown() {
        stopping = true;
        Thread t = writer;
        if (t != null) t.interrupt();
        int remaining = queue.size();
        int persisted = flush();
        if (remaining > 0) {
            log.info("[chat-event-store] Shutdown flush persisted {}/{} pending events", persisted, remaining);
        }
    }

    private void ensureWriter() {
        if (writerStarted.compareAndSet(false, true)) {
            writer = Thread.ofVirtual().name("chat-event-store-writer").start(this::writerLoop);
        }
    }

    private void writerLoop() {
        while (!stopping) {
            try {
                ChatEventEntity first = queue.poll(200, java.util.concurrent.TimeUnit.MILLISECONDS);
                if (first == null) continue;
                persistOne(first);
                flush();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            } catch (Exception e) {
                log.warn("[chat-event-store] Writer loop error: {}", e.getMessage());
            }
        }
    }

    private void persistOne(ChatEventEntity row) {
        if (mapper == null) return;
        try {
            mapper.insert(row);
        } catch (Exception e) {
            long n = persistFailures.incrementAndGet();
            if ((n & 0xFF) == 1) {
                log.warn("[chat-event-store] Insert failed ({} failures so far): {}", n, e.getMessage());
            }
        }
    }

    public record StoredEvent(long seq, String name, String json) {}
}