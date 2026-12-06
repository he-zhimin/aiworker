package com.aiworker.channel.feishu;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 令牌桶节流：突发额度内立即放行，超出后按配置速率阻塞。
 */
class FeishuRateLimiterTest {

    @Test
    @DisplayName("third acquire at 2 QPS waits for the next token")
    void blocksAfterBurst() throws Exception {
        FeishuRateLimiter limiter = new FeishuRateLimiter(1L, 2);
        limiter.acquire(); // burst token 1
        limiter.acquire(); // burst token 2
        long startedAt = System.nanoTime();
        limiter.acquire(); // 需等待约 500ms
        long waitedMs = (System.nanoTime() - startedAt) / 1_000_000L;
        assertTrue(waitedMs >= 350L, "expected a rate-limit wait, got " + waitedMs + "ms");
    }

    @Test
    @DisplayName("high configured QPS does not throttle burst traffic")
    void highQpsDoesNotThrottle() throws Exception {
        FeishuRateLimiter limiter = new FeishuRateLimiter(2L, 10_000);
        long startedAt = System.nanoTime();
        for (int i = 0; i < 500; i++) {
            limiter.acquire();
        }
        long elapsedMs = (System.nanoTime() - startedAt) / 1_000_000L;
        assertTrue(elapsedMs < 2_000L, "unexpected throttling: " + elapsedMs + "ms");
    }
}