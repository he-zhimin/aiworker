package com.aiworker.common.security;

import java.util.Locale;
import java.util.Map;

/**
 * Strips credential-bearing variables from an environment before it is handed
 * to a child process. Key matching is case-insensitive and substring-based so
 * provider-prefixed names ({@code AWS_SECRET_ACCESS_KEY}, {@code openai_api_key},
 * {@code AIWORKER_GIT_TOKEN}) are all caught without an exhaustive list.
 */
public final class SecretEnvFilter {

    private static final String[] SENSITIVE_MARKERS = {
            "KEY", "SECRET", "TOKEN", "PASSWORD", "CREDENTIAL"
    };

    private SecretEnvFilter() {
    }

    public static boolean isSensitiveKey(String key) {
        if (key == null || key.isEmpty()) {
            return false;
        }
        String upper = key.toUpperCase(Locale.ROOT);
        for (String marker : SENSITIVE_MARKERS) {
            if (upper.contains(marker)) {
                return true;
            }
        }
        return false;
    }

    public static Map<String, String> stripSensitive(Map<String, String> env) {
        if (env != null) {
            env.keySet().removeIf(SecretEnvFilter::isSensitiveKey);
        }
        return env;
    }
}
