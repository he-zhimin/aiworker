package com.aiworker.channel;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import com.aiworker.channel.model.InboundDedupEntry;
import com.aiworker.channel.repository.InboundDedupMapper;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * TTL- and capacity-bounded claim register for inbound channel messages.
 *
 * <p>One shared implementation for every channel. Before this existed, four
 * adapters carried four hand-rolled variants (a 500-entry LRU, an unbounded
 * set halved on overflow, an access-ordered map) and four adapters carried
 * none at all — DingTalk among them, which is why a redelivered DingTalk
 * message produced a second full answer.
 *
 * <p>A message is identified by {@code channelId + identity}, where identity is
 * the platform message id (see
 * {@link ChannelMessageRouter#inboundIdentity(ChannelMessage)}). Scoping by
 * channel keeps two channels of the same type from colliding on a platform id
 * that is only unique per app.
 *
 * <p>Three operations, matching the three things a caller needs:
 * <ul>
 *   <li>{@link #claim} — take ownership of a message. The first caller gets
 *       {@code true} and proceeds; a redelivery inside the TTL gets
 *       {@code false} and must drop the message.</li>
 *   <li>{@link #contains} — peek without claiming, so an adapter can drop a
 *       known redelivery <em>before</em> expensive inbound work (media
 *       download, payload decryption) and still leave the authoritative claim
 *       to the router.</li>
 *   <li>{@link #release} — give a claim back when the message was never handed
 *       off for processing (e.g. the channel queue was full), so the
 *       platform's own retry can still get through.</li>
 * </ul>
 *
 * <p>Fail-open by design: a blank identity means "this platform gave us
 * nothing stable to dedup on", and the message is always let through. Dropping
 * a real message is worse than answering a redelivery twice.
 *
 * <p>入站消息去重登记表（TTL + 容量双约束），全渠道共用一份实现。
 */
@Slf4j
@Component
@EnableConfigurationProperties(ChannelDedupProperties.class)
public class InboundMessageDeduplicator {

    private final ChannelDedupProperties props;

    /**
     * Claimed identity -> claim timestamp (epoch millis). Insertion-ordered so
     * the eldest entries sit at the head and overflow trimming is a head scan.
     * Guarded by its own monitor — claims are short, contended only by the
     * channel intake threads.
     */
    private final LinkedHashMap<String, Long> claims = new LinkedHashMap<>();

    /** 持久化认领表；{@code null} 时只能走进程内实现（单测手工构造）。 */
    private final InboundDedupMapper mapper;

    private final AtomicBoolean dbFallbackWarned = new AtomicBoolean(false);

    /** 单测/兼容用：无 Mapper，始终走进程内实现。 */
    public InboundMessageDeduplicator(ChannelDedupProperties props) {
        this(props, (InboundDedupMapper) null);
    }

    @Autowired
    public InboundMessageDeduplicator(ChannelDedupProperties props,
                                      ObjectProvider<InboundDedupMapper> mapperProvider) {
        this(props, mapperProvider != null ? mapperProvider.getIfAvailable() : null);
    }

    InboundMessageDeduplicator(ChannelDedupProperties props, InboundDedupMapper mapper) {
        this.props = props;
        this.mapper = mapper;
    }

    /**
     * Take ownership of an inbound message.
     *
     * @return {@code true} when the caller owns this message and should process
     *         it; {@code false} when it is a redelivery already claimed inside
     *         the TTL window and must be dropped
     */
    public boolean claim(Long channelId, String identity) {
        return claim(channelId, identity, false);
    }

    /**
     * @param forceDb true 时无视 {@code store} 配置强制走持久化认领（webhook
     *                接入的渠道由路由层传入：事件可能落到任意实例，进程内
     *                登记表无法跨节点去重）
     */
    public boolean claim(Long channelId, String identity, boolean forceDb) {
        String key = key(channelId, identity);
        if (key == null || !props.isEnabled()) {
            return true;
        }
        if (useDb(forceDb)) {
            return claimDb(key);
        }
        long now = System.currentTimeMillis();
        long ttlMs = ttlMillis();
        synchronized (claims) {
            Long claimedAt = claims.get(key);
            if (claimedAt != null && now - claimedAt < ttlMs) {
                return false;
            }
            // Either new, or an expired claim being retaken. Remove first so
            // the re-insert moves the entry to the tail — insertion order is
            // what the overflow trim relies on to find the eldest claims.
            claims.remove(key);
            claims.put(key, now);
            if (claims.size() > props.getMaxSize()) {
                trim(now, ttlMs);
            }
            return true;
        }
    }

    /**
     * Peek at a claim without taking one. Lets an adapter short-circuit a
     * redelivery before doing expensive inbound work while leaving the single
     * authoritative claim to the router.
     */
    public boolean contains(Long channelId, String identity) {
        String key = key(channelId, identity);
        if (key == null || !props.isEnabled()) {
            return false;
        }
        if (useDb(false)) {
            return containsDb(key);
        }
        long now = System.currentTimeMillis();
        long ttlMs = ttlMillis();
        synchronized (claims) {
            Long claimedAt = claims.get(key);
            if (claimedAt == null) {
                return false;
            }
            if (now - claimedAt < ttlMs) {
                return true;
            }
            claims.remove(key);
            return false;
        }
    }

    /**
     * Hand a claim back. Call this only when the message was never handed off
     * for processing — a turn that ran and failed keeps its claim, because the
     * user already received the error and a platform retry would just send a
     * second one.
     */
    public void release(Long channelId, String identity) {
        String key = key(channelId, identity);
        if (key == null) {
            return;
        }
        if (useDb(false)) {
            try {
                mapper.deleteById(key);
            } catch (Exception e) {
                log.warn("[dedup] DB release failed (key={}): {}", key, e.getMessage());
            }
            return;
        }
        synchronized (claims) {
            claims.remove(key);
        }
    }

    /**
     * Drop every in-memory claim. Called when a channel restarts.
     *
     * <p>db 存储下刻意不清表：认领行按 TTL 自行过期，跨节点清空会让
     * 其他实例正在抑制的重投重新打进业务流程。
     */
    public void clear() {
        synchronized (claims) {
            claims.clear();
        }
    }

    /** Live claim count. Package-private for tests. */
    int size() {
        if (useDb(false)) {
            try {
                return Math.toIntExact(mapper.selectCount(null));
            } catch (Exception e) {
                log.warn("[dedup] DB size query failed: {}", e.getMessage());
                return 0;
            }
        }
        synchronized (claims) {
            return claims.size();
        }
    }

    /**
     * db store 的过期行清理。过期行不再抑制重投，删掉即可；周期由
     * {@code aiworker.channel.dedup.cleanup-interval-ms} 控制（默认 10 分钟）。
     */
    @Scheduled(fixedDelayString = "${aiworker.channel.dedup.cleanup-interval-ms:600000}",
            initialDelayString = "${aiworker.channel.dedup.cleanup-interval-ms:600000}")
    public void cleanupExpiredDbClaims() {
        if (!useDb(false)) {
            return;
        }
        LocalDateTime cutoff = LocalDateTime.now().minus(Duration.ofMillis(ttlMillis()));
        try {
            int deleted = mapper.delete(new LambdaQueryWrapper<InboundDedupEntry>()
                    .lt(InboundDedupEntry::getClaimedAt, cutoff));
            if (deleted > 0) {
                log.debug("[dedup] Cleaned {} expired DB claims (cutoff={})", deleted, cutoff);
            }
        } catch (Exception e) {
            log.warn("[dedup] DB cleanup failed: {}", e.getMessage());
        }
    }

    // ==================== 持久化认领 ====================

    private boolean useDb(boolean forceDb) {
        boolean configured = forceDb || "db".equalsIgnoreCase(trimmedStore());
        if (!configured) {
            return false;
        }
        if (mapper != null) {
            return true;
        }
        if (dbFallbackWarned.compareAndSet(false, true)) {
            log.warn("[dedup] store=db requested but no mapper available; falling back to in-memory");
        }
        return false;
    }

    private String trimmedStore() {
        String s = props.getStore();
        return s == null ? "memory" : s.trim();
    }

    /**
     * 先 INSERT 抢占；主键冲突说明别人已持有（含过期未清理的行），再用带
     * TTL 条件的 UPDATE 接管。两个实例同时重投时，行锁保证只有一方拿到
     * {@code updated > 0}。任何非冲突异常都 fail-open —— 去重永远不能成为
     * 丢消息的理由。
     */
    private boolean claimDb(String key) {
        LocalDateTime now = LocalDateTime.now();
        InboundDedupEntry row = new InboundDedupEntry();
        row.setDedupKey(key);
        row.setClaimedAt(now);
        try {
            mapper.insert(row);
            return true;
        } catch (DuplicateKeyException dup) {
            try {
                LocalDateTime staleBefore = now.minus(Duration.ofMillis(ttlMillis()));
                int updated = mapper.update(null, new LambdaUpdateWrapper<InboundDedupEntry>()
                        .eq(InboundDedupEntry::getDedupKey, key)
                        .lt(InboundDedupEntry::getClaimedAt, staleBefore)
                        .set(InboundDedupEntry::getClaimedAt, now));
                return updated > 0;
            } catch (Exception e) {
                log.warn("[dedup] DB takeover failed (key={}); failing open: {}", key, e.getMessage());
                return true;
            }
        } catch (Exception e) {
            log.warn("[dedup] DB claim failed (key={}); failing open: {}", key, e.getMessage());
            return true;
        }
    }

    private boolean containsDb(String key) {
        try {
            InboundDedupEntry row = mapper.selectById(key);
            if (row == null || row.getClaimedAt() == null) {
                return false;
            }
            return Duration.between(row.getClaimedAt(), LocalDateTime.now()).toMillis() < ttlMillis();
        } catch (Exception e) {
            log.warn("[dedup] DB contains failed (key={}); failing open: {}", key, e.getMessage());
            return false;
        }
    }

    /**
     * Evict expired claims first; if the map is still over capacity (every
     * entry fresh under sustained traffic), drop the eldest until it fits.
     * Caller holds the monitor.
     */
    private void trim(long now, long ttlMs) {
        claims.entrySet().removeIf(e -> now - e.getValue() >= ttlMs);
        int overflow = claims.size() - props.getMaxSize();
        if (overflow <= 0) {
            return;
        }
        Iterator<Map.Entry<String, Long>> it = claims.entrySet().iterator();
        for (int i = 0; i < overflow && it.hasNext(); i++) {
            it.next();
            it.remove();
        }
        log.debug("[dedup] Trimmed {} eldest claims (cap={})", overflow, props.getMaxSize());
    }

    private long ttlMillis() {
        Duration ttl = props.getTtl();
        return ttl != null ? Math.max(1L, ttl.toMillis()) : Duration.ofMinutes(5).toMillis();
    }

    /**
     * Compose the tracking key, or {@code null} when there is nothing stable to
     * track. Scoped by channel id so two channels of the same type can't
     * collide on a per-app platform id.
     */
    private static String key(Long channelId, String identity) {
        if (identity == null || identity.isBlank()) {
            return null;
        }
        return (channelId == null ? "-" : channelId.toString()) + ":" + identity;
    }
}
