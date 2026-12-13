package com.aiworker.codeproject.pr;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Map;

/**
 * 托管平台 HTTP 调用的小工具：统一超时、JSON 解析与错误信息提取。
 * 不记录请求头，避免 token 泄漏。
 */
final class PrHttp {

    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(10);
    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(30);

    private static final HttpClient CLIENT = HttpClient.newBuilder()
            .connectTimeout(CONNECT_TIMEOUT)
            .build();
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private PrHttp() {}

    record Response(int status, JsonNode json, String raw) {
        boolean ok() {
            return status >= 200 && status < 300;
        }

        String errorText() {
            if (json != null) {
                String message = json.path("message").asText("");
                if (!message.isBlank()) return message;
                String error = json.path("error").asText("");
                if (!error.isBlank()) return error;
            }
            String rawTrimmed = raw == null ? "" : raw.strip();
            if (!rawTrimmed.isEmpty()) {
                return rawTrimmed.length() > 500 ? rawTrimmed.substring(0, 500) : rawTrimmed;
            }
            return "HTTP " + status;
        }
    }

    static Response postJson(URI uri, Map<String, String> headers, String jsonBody) {
        HttpRequest.Builder builder = HttpRequest.newBuilder(uri)
                .timeout(REQUEST_TIMEOUT)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(jsonBody));
        headers.forEach(builder::header);
        return send(builder.build());
    }

    static Response putJson(URI uri, Map<String, String> headers, String jsonBody) {
        HttpRequest.Builder builder = HttpRequest.newBuilder(uri)
                .timeout(REQUEST_TIMEOUT)
                .header("Content-Type", "application/json")
                .PUT(HttpRequest.BodyPublishers.ofString(jsonBody == null ? "{}" : jsonBody));
        headers.forEach(builder::header);
        return send(builder.build());
    }

    static Response getJson(URI uri, Map<String, String> headers) {
        HttpRequest.Builder builder = HttpRequest.newBuilder(uri)
                .timeout(REQUEST_TIMEOUT)
                .GET();
        headers.forEach(builder::header);
        return send(builder.build());
    }

    private static Response send(HttpRequest request) {
        HttpResponse<String> response;
        try {
            response = CLIENT.send(request, HttpResponse.BodyHandlers.ofString());
        } catch (IOException e) {
            return new Response(0, null, "request failed: " + e.getMessage());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return new Response(0, null, "request interrupted");
        }

        JsonNode json = null;
        try {
            json = MAPPER.readTree(response.body());
        } catch (IOException ignored) {
            // Non-JSON error page — raw body is used for the error message.
        }
        return new Response(response.statusCode(), json, response.body());
    }
}
