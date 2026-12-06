package com.aiworker.channel.feishu;

import com.aiworker.channel.ChannelMessageRouter;
import com.aiworker.channel.model.ChannelEntity;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.lang.reflect.Field;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 单飞刷新：50 个并发调用只打一次 token 端点；刷新失败时保留旧 token
 * 并在退避窗口内不再重试（防止并发 401 → token 端点雪崩）。
 */
class FeishuTokenRefreshTest {

    private static final String TOKEN_JSON =
            "{\"code\":0,\"msg\":\"ok\",\"tenant_access_token\":\"tok-1\",\"expire\":7200}";

    private FeishuChannelAdapter newAdapter() {
        ChannelEntity ch = new ChannelEntity();
        ch.setId(1L);
        ch.setChannelType("feishu");
        ch.setConfigJson("{\"app_id\":\"app\",\"app_secret\":\"secret\"}");
        return new FeishuChannelAdapter(ch, mock(ChannelMessageRouter.class), new ObjectMapper());
    }

    private static void setField(Object target, String name, Object value) throws Exception {
        Field f = FeishuChannelAdapter.class.getDeclaredField(name);
        f.setAccessible(true);
        f.set(target, value);
    }

    private static Object getField(Object target, String name) throws Exception {
        Field f = FeishuChannelAdapter.class.getDeclaredField(name);
        f.setAccessible(true);
        return f.get(target);
    }

    @SuppressWarnings("unchecked")
    private HttpClient stubHttp(AtomicInteger calls, long sleepMs) throws Exception {
        HttpClient http = mock(HttpClient.class);
        HttpResponse<String> response = mock(HttpResponse.class);
        when(response.body()).thenReturn(TOKEN_JSON);
        when(response.statusCode()).thenReturn(200);
        when(http.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class)))
                .thenAnswer(invocation -> {
                    calls.incrementAndGet();
                    if (sleepMs > 0) Thread.sleep(sleepMs);
                    return response;
                });
        return http;
    }

    @Test
    @DisplayName("50 concurrent ensureTokenValid calls trigger exactly one refresh")
    void concurrentCallersShareOneRefresh() throws Exception {
        FeishuChannelAdapter adapter = newAdapter();
        AtomicInteger calls = new AtomicInteger();
        setField(adapter, "httpClient", stubHttp(calls, 80));
        setField(adapter, "tenantAccessToken", null);
        setField(adapter, "tokenExpireTime", 0L);

        int threads = 50;
        CyclicBarrier barrier = new CyclicBarrier(threads);
        List<Thread> workers = new ArrayList<>();
        for (int i = 0; i < threads; i++) {
            Thread t = new Thread(() -> {
                try {
                    barrier.await();
                } catch (Exception e) {
                    throw new RuntimeException(e);
                }
                adapter.ensureTokenValid();
            });
            workers.add(t);
            t.start();
        }
        for (Thread t : workers) t.join();

        assertEquals(1, calls.get(), "token endpoint must be hit exactly once");
        assertEquals("tok-1", getField(adapter, "tenantAccessToken"));
    }

    @Test
    @DisplayName("refresh failure keeps the old token and backs off")
    void failureKeepsOldTokenAndBacksOff() throws Exception {
        FeishuChannelAdapter adapter = newAdapter();
        AtomicInteger calls = new AtomicInteger();
        HttpClient http = mock(HttpClient.class);
        when(http.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class)))
                .thenAnswer(invocation -> {
                    calls.incrementAndGet();
                    throw new IOException("token endpoint down");
                });
        setField(adapter, "httpClient", http);
        setField(adapter, "tenantAccessToken", "old-token");
        setField(adapter, "tokenExpireTime", 0L);

        adapter.ensureTokenValid();
        assertEquals(1, calls.get());
        assertEquals("old-token", getField(adapter, "tenantAccessToken"), "stale token must be kept");

        for (int i = 0; i < 20; i++) {
            adapter.ensureTokenValid();
        }
        assertEquals(1, calls.get(), "no refresh attempts inside the failure backoff window");
        assertEquals("old-token", getField(adapter, "tenantAccessToken"));
    }
}