package com.aiworker.operations;

import com.aiworker.exception.aiworkerException;

import java.util.Map;

public final class OperationArgs {

    private OperationArgs() {
    }

    public static long requiredLong(Map<String, Object> args, String key, String operationId) {
        Object value = args == null ? null : args.get(key);
        if (value == null) {
            throw new aiworkerException(400, "missing required argument: operationId="
                    + operationId + ", argument=" + key);
        }
        if (value instanceof Number number) {
            return number.longValue();
        }
        if (value instanceof String text && text.trim().matches("-?\\d+")) {
            return Long.parseLong(text.trim());
        }
        throw new aiworkerException(400, "argument must be an integer: operationId="
                + operationId + ", argument=" + key + ", value=" + value);
    }

    public static String optionalString(Map<String, Object> args, String key, String operationId) {
        Object value = args == null ? null : args.get(key);
        if (value == null) {
            return null;
        }
        if (value instanceof String text) {
            return text.isBlank() ? null : text.trim();
        }
        if (value instanceof Number || value instanceof Boolean) {
            return String.valueOf(value);
        }
        throw new aiworkerException(400, "argument must be a string: operationId="
                + operationId + ", argument=" + key + ", value=" + value);
    }
}
