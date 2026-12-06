package com.aiworker.channel.feishu;

import com.aiworker.channel.ChannelMessageRouter;
import com.aiworker.channel.model.ChannelEntity;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 统一 HTTP 调用的重试语义：
 * 429 / 飞书频控码指数退避重试（最多 3 次尝试）；401 强刷 token 后重试一次；
 * 其他错误原样返回、不重试。
 */
class FeishuHttpRetryTest {

    private static final String TOKEN_JSON =
            "{\"code\":0,\"msg\":\"ok\",\"tenant_access_token\":\"tok-new\",\"expire\":7200}";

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

    @SuppressWarnings("unchecked")
    private static HttpResponse<String> response(int status, String body) {
        HttpResponse<String> resp = mock(HttpResponse.class);
        when(resp.statusCode()).thenReturn(status);
        when(resp.body()).thenReturn(body);
        return resp;
    }

    @SuppressWarnings("unchecked")
    private HttpResponse<String> invokeSendApi(FeishuChannelAdapter adapter,
                                               java.util.function.Function<String, HttpRequest.Builder> factory)
            throws Exception {
        Method m = FeishuChannelAdapter.class.getDeclaredMethod(
                "sendApi", String.class, java.util.function.Function.class);
        m.setAccessible(true);
        return (HttpResponse<String>) m.invoke(adapter, "test", factory);
    }

    private static HttpRequest.Builder get(String url, String token) {
        return HttpRequest.newBuilder()
                .uri(java.net.URI.create(url))
                .header("Authorization", "Bearer " + token)
                .GET();
    }

    @Test
    @DisplayName("HTTP 429 is retried with backoff, then succeeds")
    void retriesOn429() throws Exception {
        FeishuChannelAdapter adapter = newAdapter();
        AtomicInteger attempts = new AtomicInteger();
        HttpClient http = mock(HttpClient.class);
        when(http.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class)))
                .thenAnswer(inv -> attempts.incrementAndGet() == 1
                        ? response(429, "{\"code\":99991400,\"msg\":\"too many\"}")
                        : response(200, "{\"code\":0}"));
        setField(adapter, "httpClient", http);
        setField(adapter, "tenantAccessToken", "tok-old");
        setField(adapter, "tokenExpireTime", Long.MAX_VALUE);

        HttpResponse<String> result = invokeSendApi(adapter, token -> get("https://open.feishu.cn/x", token));

        assertEquals(200, result.statusCode());
        assertEquals(2, attempts.get());
    }

    @Test
    @DisplayName("business rate-limit code on HTTP 200 is treated as rate limiting")
    void retriesOnBusinessRateLimitCode() throws Exception {
        FeishuChannelAdapter adapter = newAdapter();
        AtomicInteger attempts = new AtomicInteger();
        HttpClient http = mock(HttpClient.class);
        when(http.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class)))
                .thenAnswer(inv -> attempts.incrementAndGet() == 1
                        ? response(200, "{\"code\":99991400,\"msg\":\"frequency limit\"}")
                        : response(200, "{\"code\":0}"));
        setField(adapter, "httpClient", http);
        setField(adapter, "tenantAccessToken", "tok-old");
        setField(adapter, "tokenExpireTime", Long.MAX_VALUE);

        HttpResponse<String> result = invokeSendApi(adapter, token -> get("https://open.feishu.cn/x", token));

        assertEquals(200, result.statusCode());
        assertEquals(2, attempts.get());
    }

    @Test
    @DisplayName("401 forces one token refresh and retries with the new token")
    void retriesOnceAfter401WithFreshToken() throws Exception {
        FeishuChannelAdapter adapter = newAdapter();
        List<String> tokensSeen = new ArrayList<>();
        AtomicInteger apiCalls = new AtomicInteger();
        AtomicInteger tokenCalls = new AtomicInteger();
        HttpClient http = mock(HttpClient.class);
        when(http.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class)))
                .thenAnswer(inv -> {
                    HttpRequest request = inv.getArgument(0);
                    if (request.uri().toString().contains("tenant_access_token")) {
                        tokenCalls.incrementAndGet();
                        return response(200, TOKEN_JSON);
                    }
                    return apiCalls.incrementAndGet() == 1
                            ? response(401, "{\"code\":99991663,\"msg\":\"invalid token\"}")
                            : response(200, "{\"code\":0}");
                });
        setField(adapter, "httpClient", http);
        setField(adapter, "tenantAccessToken", "tok-old");
        setField(adapter, "tokenExpireTime", Long.MAX_VALUE);

        HttpResponse<String> result = invokeSendApi(adapter, token -> {
            tokensSeen.add(token);
            return get("https://open.feishu.cn/x", token);
        });

        assertEquals(200, result.statusCode());
        assertEquals(2, apiCalls.get());
        assertEquals(1, tokenCalls.get());
        assertEquals(List.of("tok-old", "tok-new"), tokensSeen);
    }

    @Test
    @DisplayName("non-retryable errors are returned without retrying")
    void doesNotRetryOtherErrors() throws Exception {
        FeishuChannelAdapter adapter = newAdapter();
        AtomicInteger attempts = new AtomicInteger();
        HttpClient http = mock(HttpClient.class);
        when(http.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class)))
                .thenAnswer(inv -> {
                    attempts.incrementAndGet();
                    return response(400, "{\"code\":123,\"msg\":\"bad request\"}");
                });
        setField(adapter, "httpClient", http);
        setField(adapter, "tenantAccessToken", "tok-old");
        setField(adapter, "tokenExpireTime", Long.MAX_VALUE);

        HttpResponse<String> result = invokeSendApi(adapter, token -> get("https://open.feishu.cn/x", token));

        assertEquals(400, result.statusCode());
        assertEquals(1, attempts.get());
    }
}