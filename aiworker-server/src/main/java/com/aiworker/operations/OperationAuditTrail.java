package com.aiworker.operations;

import cn.hutool.json.JSONUtil;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.Map;

@Component
public class OperationAuditTrail {

    private static final int MAX_VALUE_LENGTH = 200;
    private static final int MAX_DETAIL_LENGTH = 1100;

    public String detail(OperationCaller caller, String operationId,
                         Map<String, Object> arguments, String result, String error) {
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("operationId", operationId);
        detail.put("channel", caller == null ? null : caller.channel());
        detail.put("userId", caller == null ? 0L : caller.userId());
        detail.put("username", caller == null ? null : caller.username());
        detail.put("workspaceId", caller == null ? 0L : caller.workspaceId());
        detail.put("result", result);
        if (error != null) {
            detail.put("error", truncate(error));
        }
        detail.put("arguments", sanitize(arguments));
        String json = JSONUtil.toJsonStr(detail);
        return json.length() <= MAX_DETAIL_LENGTH ? json : json.substring(0, MAX_DETAIL_LENGTH);
    }

    private static Map<String, Object> sanitize(Map<String, Object> arguments) {
        Map<String, Object> safe = new LinkedHashMap<>();
        if (arguments == null) {
            return safe;
        }
        arguments.forEach((key, value) -> {
            if (key == null) {
                return;
            }
            if (sensitive(key)) {
                safe.put(key, "***");
            } else if (value == null) {
                safe.put(key, null);
            } else if (value instanceof Number || value instanceof Boolean) {
                safe.put(key, String.valueOf(value));
            } else if (value instanceof CharSequence text) {
                safe.put(key, truncate(text.toString()));
            } else {
                safe.put(key, "<" + value.getClass().getSimpleName() + ">");
            }
        });
        return safe;
    }

    private static boolean sensitive(String key) {
        String lower = key.toLowerCase();
        return lower.contains("token") || lower.contains("secret") || lower.contains("password")
                || lower.contains("credential") || lower.contains("apikey") || lower.contains("api_key");
    }

    private static String truncate(String value) {
        return value.length() <= MAX_VALUE_LENGTH ? value : value.substring(0, MAX_VALUE_LENGTH) + "...";
    }
}
