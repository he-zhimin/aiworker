package com.aiworker.llm.chatmodel;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.reactive.function.client.ClientRequest;
import org.springframework.web.reactive.function.client.ClientResponse;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Mono;

import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

/**
 * SSE 路径必须去掉 {@code Connection: close}：JDK HttpClient 带该头时会在写完请求后
 * 立即 shutdownOutput，Node/llhttp 网关会把 FIN 当解析错误回一个空 400 与响应竞速。
 * 细节见 OpenAiCompatibleChatModelBuilder#build 的调用点注释。
 */
class StreamingConnectionHeaderTest {

    private ClientRequest captureWith(WebClient.Builder builder) {
        AtomicReference<ClientRequest> captured = new AtomicReference<>();
        builder.exchangeFunction(request -> {
            captured.set(request);
            return Mono.just(ClientResponse.create(HttpStatus.OK).build());
        });
        builder.build()
                .post()
                .uri("http://localhost/v1/chat/completions")
                .header("Connection", "close")
                .header("Authorization", "Bearer k")
                .bodyValue("{}")
                .retrieve()
                .toBodilessEntity()
                .block();
        return captured.get();
    }

    @Test
    @DisplayName("Connection header is stripped, other headers survive")
    void stripsConnectionHeader() {
        ClientRequest request = captureWith(WebClient.builder()
                .filter(OpenAiCompatibleChatModelBuilder.stripConnectionHeaderFilter()));
        assertNotNull(request);
        assertFalse(request.headers().containsKey("Connection"));
        assertEquals("Bearer k", request.headers().getFirst("Authorization"));
    }
}