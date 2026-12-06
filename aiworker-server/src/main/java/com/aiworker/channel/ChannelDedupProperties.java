package com.aiworker.channel;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/**
 * Tunables for inbound channel-message deduplication.
 *
 * <p>IM platforms redeliver the same message when an acknowledgement is late,
 * lost, or answered with a non-200 — DingTalk, WeCom and Feishu all do this.
 * Every redelivery that reaches the router starts a full, independent agent
 * turn, so the user sees the same answer twice (and the conversation gains a
 * duplicate user/assistant pair). {@link InboundMessageDeduplicator} keeps a
 * short-lived record of the message identities already claimed so a
 * redelivery is dropped instead of answered again.
 *
 * <p>入站渠道消息去重配置。平台重投同一条消息时，若不去重则每次重投都会跑一轮完整
 * 的 Agent 回合，用户看到重复答复。
 *
 * <pre>
 * aiworker:
 *   channel:
 *     dedup:
 *       enabled: true
 *       ttl: 5m
 *       max-size: 2000
 *       store: memory
 * </pre>
 */
@ConfigurationProperties(prefix = "aiworker.channel.dedup")
public class ChannelDedupProperties {

    /**
     * Master switch. When false every message is treated as new — only useful
     * when debugging a suspected false-positive drop.
     */
    private boolean enabled = true;

    /**
     * How long a claimed message identity keeps suppressing redeliveries.
     *
     * <p>Must comfortably exceed the platforms' redelivery windows (seconds to
     * low minutes) while staying short enough that a user who genuinely resends
     * the identical payload later is not silenced. Note that a resend carries a
     * fresh platform message id in every channel we support, so the TTL only
     * matters for the id-less fallback identity.
     */
    private Duration ttl = Duration.ofMinutes(5);

    /**
     * Hard cap on tracked identities. Reached only under sustained traffic
     * within one TTL window; the oldest claims are dropped first.
     * Ignored by the {@code db} store, whose bound is the TTL cleanup.
     */
    private int maxSize = 2000;

    /**
     * {@code memory}（默认，单实例）或 {@code db}（多实例 / webhook）。
     *
     * <p>进程内实现无法跨节点去重：webhook 事件可能被投递到任意实例，
     * 因此 {@code ChannelMessageRouter} 对 {@code connection_mode=webhook}
     * 的渠道强制走 db（无需改这里）。只有希望 WS / 轮询模式也跨实例去重时，
     * 才需要显式配置 {@code store: db}。
     */
    private String store = "memory";

    /** db store 的过期行清理周期（毫秒）。 */
    private long cleanupIntervalMs = 600_000L;

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public Duration getTtl() {
        return ttl;
    }

    public void setTtl(Duration ttl) {
        this.ttl = ttl;
    }

    public int getMaxSize() {
        return maxSize;
    }

    public void setMaxSize(int maxSize) {
        this.maxSize = maxSize;
    }

    public String getStore() {
        return store;
    }

    public void setStore(String store) {
        this.store = store;
    }

    public long getCleanupIntervalMs() {
        return cleanupIntervalMs;
    }

    public void setCleanupIntervalMs(long cleanupIntervalMs) {
        this.cleanupIntervalMs = cleanupIntervalMs;
    }
}
