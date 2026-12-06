package com.aiworker.channel.feishu;

import io.micrometer.core.instrument.Metrics;

import java.util.concurrent.TimeUnit;

/**
 * 每渠道出站令牌桶。飞书消息 API 的频控按应用维度计算，多个 worker
 * 共享同一个桶才能把总速率压在阈值内。
 *
 * <p>阻塞式 {@link #acquire()}：worker 拿不到令牌时休眠到下一个令牌可用，
 * 等待次数计入 {@code feishu.send.rate_limited}，便于区分"被频控"与"被队列削峰"。
 */
final class FeishuRateLimiter {

    private final long channelId;
    private final double permitsPerSecond;
    private final double capacity;

    private double tokens;
    private long lastRefillNanos;

    FeishuRateLimiter(long channelId, long permitsPerSecond) {
        if (permitsPerSecond <= 0) {
            throw new IllegalArgumentException("permitsPerSecond must be > 0");
        }
        this.channelId = channelId;
        this.permitsPerSecond = permitsPerSecond;
        // 允许 1 秒的突发额度，吸收"一次回复拆多段"这类瞬时尖峰。
        this.capacity = permitsPerSecond;
        this.tokens = capacity;
        this.lastRefillNanos = System.nanoTime();
    }

    /** 阻塞直到取得一个令牌；线程中断时抛 {@link InterruptedException}。 */
    synchronized void acquire() throws InterruptedException {
        boolean waited = false;
        while (true) {
            refill();
            if (tokens >= 1.0d) {
                tokens -= 1.0d;
                return;
            }
            if (!waited) {
                waited = true;
                Metrics.globalRegistry
                        .counter("feishu.send.rate_limited", "channel", String.valueOf(channelId))
                        .increment();
            }
            double missing = 1.0d - tokens;
            long waitMs = (long) Math.ceil(missing / permitsPerSecond * 1000.0d);
            wait(Math.max(1L, waitMs));
        }
    }

    private void refill() {
        long now = System.nanoTime();
        double elapsedSeconds = (now - lastRefillNanos) / (double) TimeUnit.SECONDS.toNanos(1);
        if (elapsedSeconds <= 0) return;
        tokens = Math.min(capacity, tokens + elapsedSeconds * permitsPerSecond);
        lastRefillNanos = now;
    }
}