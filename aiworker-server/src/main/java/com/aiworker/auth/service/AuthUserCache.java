package com.aiworker.auth.service;

import com.aiworker.auth.model.UserEntity;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.function.Function;

/**
 * Short-TTL cache for {@code aiworker_user} lookups by username.
 *
 * <p>Every authenticated HTTP request resolves the user at least once
 * ({@code JwtAuthFilter}), usually two or three times more
 * ({@code WorkspaceAccessInterceptor}, {@code AgentAccessInterceptor},
 * controllers). Under hundreds of concurrent SSE connections that repeated
 * point read dominates otherwise-idle database traffic, so a 60-second
 * in-process cache removes it without making role/enabled changes feel stale.
 *
 * <p><b>Consistency:</b> the TTL is the backstop; known writes in
 * {@link AuthService}, {@code AgentAccessService} and SSO user creation
 * invalidate explicitly, so an admin demoting or disabling an account takes
 * effect on the next request rather than after the TTL.
 *
 * <p><b>Contract:</b> cached entities are shared across callers —
 * treat the returned object as read-only. Mutations must go through
 * {@link AuthService}, which invalidates.
 */
@Slf4j
@Component
public class AuthUserCache {

    private final Cache<String, UserEntity> cache;

    public AuthUserCache(@Value("${aiworker.auth.user-cache.enabled:true}") boolean enabled,
                         @Value("${aiworker.auth.user-cache.ttl-seconds:60}") long ttlSeconds,
                         @Value("${aiworker.auth.user-cache.max-size:5000}") long maxSize) {
        this.cache = enabled
                ? Caffeine.newBuilder()
                        .expireAfterWrite(Duration.ofSeconds(Math.max(1, ttlSeconds)))
                        .maximumSize(Math.max(64, maxSize))
                        .build()
                : null;
        if (!enabled) {
            log.info("[AuthUserCache] disabled — every request reads aiworker_user");
        }
    }

    /** Resolve {@code username} through the cache, loading on miss. */
    public UserEntity get(String username, Function<String, UserEntity> loader) {
        if (username == null || username.isBlank()) {
            return null;
        }
        if (cache == null) {
            return loader.apply(username);
        }
        return cache.get(username, loader);
    }

    public void invalidate(String username) {
        if (cache != null && username != null && !username.isBlank()) {
            cache.invalidate(username);
        }
    }

    public void invalidateAll() {
        if (cache != null) {
            cache.invalidateAll();
        }
    }
}