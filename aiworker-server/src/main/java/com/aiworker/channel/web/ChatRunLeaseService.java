package com.aiworker.channel.web;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import com.aiworker.channel.web.repository.ChatRunLeaseEntity;
import com.aiworker.channel.web.repository.ChatRunLeaseMapper;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.UUID;

/**
 * Opt-in cross-node run lease: at most one instance runs an agent turn for a
 * given conversation. Without it, two nodes receiving the same user message
 * (LB retry, user double-click on different backends, webhook redelivery to
 * another node) would both stream and both persist an assistant reply.
 *
 * <p><b>Off by default</b> ({@code aiworker.stream.run-lease.enabled=false}) —
 * a single instance gains nothing but DB writes. Enable together with
 * {@code aiworker.stream.event-store.enabled} when the load balancer cannot
 * pin {@code conversationId} to one node.
 *
 * <p><b>Failure model:</b> acquire/renew fail open. Racy or DB-down situations
 * must not reject a legitimate user message; a duplicate run is recoverable,
 * a dropped message is not. The lease is renewed from the run heartbeat and
 * released on terminal completion, and expires on its own ({@code ttl-seconds},
 * default 60) after a crash.
 */
@Slf4j
@Component
public class ChatRunLeaseService {

    private final ChatRunLeaseMapper mapper;
    private final boolean enabled;
    private final long ttlSeconds;
    private final String owner;

    @Autowired
    public ChatRunLeaseService(ObjectProvider<ChatRunLeaseMapper> mapperProvider,
                               @Value("${aiworker.stream.run-lease.enabled:false}") boolean enabled,
                               @Value("${aiworker.stream.run-lease.ttl-seconds:60}") long ttlSeconds,
                               @Value("${aiworker.stream.run-lease.instance-id:}") String instanceId) {
        this(mapperProvider.getIfAvailable(), enabled, ttlSeconds,
                (instanceId == null || instanceId.isBlank())
                        ? UUID.randomUUID().toString()
                        : instanceId.trim());
    }

    /** Test / manual wiring. */
    ChatRunLeaseService(ChatRunLeaseMapper mapper, boolean enabled, long ttlSeconds, String owner) {
        this.mapper = mapper;
        this.enabled = enabled && mapper != null;
        this.ttlSeconds = Math.max(5, ttlSeconds);
        this.owner = owner;
        if (enabled && mapper == null) {
            log.warn("[run-lease] enabled but no mapper available; run leases disabled");
        }
    }

    public boolean isEnabled() {
        return enabled;
    }

    public String owner() {
        return owner;
    }

    /**
     * Take (or renew) the lease for {@code conversationId}.
     *
     * @return true when this node may run the conversation; false when another
     *         live node holds a non-expired lease
     */
    public boolean tryAcquire(String conversationId) {
        if (!enabled || conversationId == null) {
            return true;
        }
        LocalDateTime now = LocalDateTime.now();
        LocalDateTime until = now.plusSeconds(ttlSeconds);
        try {
            int updated = mapper.update(null, new LambdaUpdateWrapper<ChatRunLeaseEntity>()
                    .eq(ChatRunLeaseEntity::getConversationId, conversationId)
                    .and(w -> w.eq(ChatRunLeaseEntity::getOwner, owner)
                            .or().lt(ChatRunLeaseEntity::getLeaseUntil, now))
                    .set(ChatRunLeaseEntity::getOwner, owner)
                    .set(ChatRunLeaseEntity::getLeaseUntil, until)
                    .set(ChatRunLeaseEntity::getStatus, "running")
                    .set(ChatRunLeaseEntity::getUpdatedAt, now));
            if (updated > 0) {
                return true;
            }
            // No row, or a foreign live lease. INSERT decides the race.
            ChatRunLeaseEntity row = new ChatRunLeaseEntity();
            row.setConversationId(conversationId);
            row.setOwner(owner);
            row.setLeaseUntil(until);
            row.setStatus("running");
            row.setUpdatedAt(now);
            mapper.insert(row);
            return true;
        } catch (DuplicateKeyException e) {
            log.info("[run-lease] Conversation {} is owned by another live node", conversationId);
            return false;
        } catch (Exception e) {
            log.warn("[run-lease] Acquire failed for {}; failing open: {}", conversationId, e.getMessage());
            return true;
        }
    }

    /**
     * Take over ownership unconditionally. Used by approval replay: the run
     * that parked on {@code await_approval} may be heartbeating on its
     * original node, but the approval can legitimately arrive on another node.
     */
    public void forceAcquire(String conversationId) {
        if (!enabled || conversationId == null) {
            return;
        }
        LocalDateTime now = LocalDateTime.now();
        LocalDateTime until = now.plusSeconds(ttlSeconds);
        try {
            int updated = mapper.update(null, new LambdaUpdateWrapper<ChatRunLeaseEntity>()
                    .eq(ChatRunLeaseEntity::getConversationId, conversationId)
                    .set(ChatRunLeaseEntity::getOwner, owner)
                    .set(ChatRunLeaseEntity::getLeaseUntil, until)
                    .set(ChatRunLeaseEntity::getStatus, "running")
                    .set(ChatRunLeaseEntity::getUpdatedAt, now));
            if (updated > 0) {
                return;
            }
            ChatRunLeaseEntity row = new ChatRunLeaseEntity();
            row.setConversationId(conversationId);
            row.setOwner(owner);
            row.setLeaseUntil(until);
            row.setStatus("running");
            row.setUpdatedAt(now);
            mapper.insert(row);
        } catch (DuplicateKeyException e) {
            // Lost an insert race — the row now exists, force it over.
            try {
                mapper.update(null, new LambdaUpdateWrapper<ChatRunLeaseEntity>()
                        .eq(ChatRunLeaseEntity::getConversationId, conversationId)
                        .set(ChatRunLeaseEntity::getOwner, owner)
                        .set(ChatRunLeaseEntity::getLeaseUntil, until)
                        .set(ChatRunLeaseEntity::getUpdatedAt, now));
            } catch (Exception inner) {
                log.warn("[run-lease] Force acquire failed for {}: {}", conversationId, inner.getMessage());
            }
        } catch (Exception e) {
            log.warn("[run-lease] Force acquire failed for {}: {}", conversationId, e.getMessage());
        }
    }

    /** Extend the lease while the run is alive. Silent no-op when not owned. */
    public void renew(String conversationId) {
        if (!enabled || conversationId == null) {
            return;
        }
        try {
            int updated = mapper.update(null, new LambdaUpdateWrapper<ChatRunLeaseEntity>()
                    .eq(ChatRunLeaseEntity::getConversationId, conversationId)
                    .eq(ChatRunLeaseEntity::getOwner, owner)
                    .set(ChatRunLeaseEntity::getLeaseUntil, LocalDateTime.now().plusSeconds(ttlSeconds))
                    .set(ChatRunLeaseEntity::getUpdatedAt, LocalDateTime.now()));
            if (updated == 0) {
                log.warn("[run-lease] Lease for {} is no longer owned by {} (taken over?)", conversationId, owner);
            }
        } catch (Exception e) {
            log.warn("[run-lease] Renew failed for {}: {}", conversationId, e.getMessage());
        }
    }

    /** Release on terminal completion. Safe to call multiple times. */
    public void release(String conversationId) {
        if (!enabled || conversationId == null) {
            return;
        }
        try {
            mapper.delete(new LambdaQueryWrapper<ChatRunLeaseEntity>()
                    .eq(ChatRunLeaseEntity::getConversationId, conversationId)
                    .eq(ChatRunLeaseEntity::getOwner, owner));
        } catch (Exception e) {
            log.warn("[run-lease] Release failed for {}: {}", conversationId, e.getMessage());
        }
    }

    /** Hourly sweep of leases that expired long ago (crashed nodes). */
    @Scheduled(fixedDelayString = "${aiworker.stream.run-lease.cleanup-interval-ms:600000}",
            initialDelayString = "${aiworker.stream.run-lease.cleanup-interval-ms:600000}")
    public void cleanupExpired() {
        if (!enabled) return;
        LocalDateTime cutoff = LocalDateTime.now().minus(Duration.ofHours(1));
        try {
            int deleted = mapper.delete(new LambdaQueryWrapper<ChatRunLeaseEntity>()
                    .lt(ChatRunLeaseEntity::getLeaseUntil, cutoff));
            if (deleted > 0) {
                log.info("[run-lease] Cleaned {} expired leases (cutoff={})", deleted, cutoff);
            }
        } catch (Exception e) {
            log.warn("[run-lease] Cleanup failed: {}", e.getMessage());
        }
    }
}