package com.aiworker.security.credentials;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.util.function.Function;

/**
 * Resolves outbound git/PR credentials from the environment with a strict
 * scope order so a tenant or project can override the global default without
 * the global token ever leaking across scopes.
 *
 * <ul>
 *   <li>git: {@code AIWORKER_GIT_TOKEN_WS_<id>} → {@code AIWORKER_GIT_TOKEN}</li>
 *   <li>PR: {@code AIWORKER_PR_TOKEN_PROJECT_<id>} → {@code AIWORKER_PR_TOKEN_WS_<id>}
 *       → {@code AIWORKER_PR_TOKEN}</li>
 * </ul>
 *
 * <p>Blank values count as missing. Returns {@code null} when nothing is set.
 */
@Component
public class CredentialResolver {

    private final Function<String, String> env;

    @Autowired
    public CredentialResolver() {
        this(System::getenv);
    }

    public CredentialResolver(Function<String, String> env) {
        this.env = env == null ? key -> null : env;
    }

    public String gitToken(long workspaceId) {
        return firstNonBlank(
                "AIWORKER_GIT_TOKEN_WS_" + workspaceId,
                "AIWORKER_GIT_TOKEN");
    }

    public String prToken(long workspaceId, long projectId) {
        return firstNonBlank(
                "AIWORKER_PR_TOKEN_PROJECT_" + projectId,
                "AIWORKER_PR_TOKEN_WS_" + workspaceId,
                "AIWORKER_PR_TOKEN");
    }

    private String firstNonBlank(String... keys) {
        for (String key : keys) {
            String value = env.apply(key);
            if (value != null && !value.isBlank()) {
                return value;
            }
        }
        return null;
    }
}
