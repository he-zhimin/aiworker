package com.aiworker.auth.service;

import com.aiworker.auth.model.UserEntity;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

/**
 * 鉴权用户缓存：命中不落库、失效后重查、关闭后每次直查。
 */
class AuthUserCacheTest {

    private static UserEntity user(String username) {
        UserEntity u = new UserEntity();
        u.setUsername(username);
        return u;
    }

    @Test
    @DisplayName("repeated lookups within the TTL hit the cache")
    void servesFromCache() {
        AuthUserCache cache = new AuthUserCache(true, 60, 100);
        AtomicInteger loads = new AtomicInteger();
        UserEntity expected = user("alice");

        UserEntity first = cache.get("alice", name -> { loads.incrementAndGet(); return expected; });
        UserEntity second = cache.get("alice", name -> { loads.incrementAndGet(); return expected; });

        assertSame(expected, first);
        assertSame(expected, second);
        assertEquals(1, loads.get());
    }

    @Test
    @DisplayName("invalidate forces the next lookup to hit the database")
    void invalidateForcesReload() {
        AuthUserCache cache = new AuthUserCache(true, 60, 100);
        AtomicInteger loads = new AtomicInteger();
        cache.get("bob", name -> { loads.incrementAndGet(); return user(name); });

        cache.invalidate("bob");
        cache.get("bob", name -> { loads.incrementAndGet(); return user(name); });

        assertEquals(2, loads.get());
    }

    @Test
    @DisplayName("disabled cache always loads")
    void disabledBypassesCache() {
        AuthUserCache cache = new AuthUserCache(false, 60, 100);
        AtomicInteger loads = new AtomicInteger();
        cache.get("carol", name -> { loads.incrementAndGet(); return user(name); });
        cache.get("carol", name -> { loads.incrementAndGet(); return user(name); });

        assertEquals(2, loads.get());
    }

    @Test
    @DisplayName("blank username never reaches the loader")
    void blankUsernameShortCircuits() {
        AuthUserCache cache = new AuthUserCache(true, 60, 100);
        AtomicInteger loads = new AtomicInteger();

        assertNull(cache.get(null, name -> { loads.incrementAndGet(); return user(name); }));
        assertNull(cache.get("  ", name -> { loads.incrementAndGet(); return user(name); }));
        assertEquals(0, loads.get());
    }
}