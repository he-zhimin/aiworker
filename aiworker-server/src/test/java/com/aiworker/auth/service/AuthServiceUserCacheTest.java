package com.aiworker.auth.service;

import com.aiworker.auth.model.UserEntity;
import com.aiworker.auth.repository.UserMapper;
import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.apache.ibatis.session.Configuration;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@code findByUsername} 走缓存；密码修改等写操作会主动失效。
 */
class AuthServiceUserCacheTest {

    private UserMapper userMapper;
    private BCryptPasswordEncoder encoder;
    private AuthService authService;

    @BeforeAll
    static void initMyBatisPlusCache() {
        TableInfoHelper.initTableInfo(
                new MapperBuilderAssistant(new Configuration(), ""),
                UserEntity.class);
    }

    @BeforeEach
    void setUp() {
        userMapper = mock(UserMapper.class);
        encoder = mock(BCryptPasswordEncoder.class);
        authService = new AuthService(userMapper, encoder, new AuthUserCache(true, 60, 100));
    }

    @Test
    @DisplayName("findByUsername loads once and reuses the cached entity")
    void findByUsernameIsCached() {
        UserEntity alice = new UserEntity();
        alice.setId(1L);
        alice.setUsername("alice");
        when(userMapper.selectOne(any(Wrapper.class))).thenReturn(alice);

        UserEntity first = authService.findByUsername("alice");
        UserEntity second = authService.findByUsername("alice");

        assertSame(alice, first);
        assertSame(alice, second);
        verify(userMapper, times(1)).selectOne(any(Wrapper.class));
    }

    @Test
    @DisplayName("changing a password invalidates the cached user")
    void passwordChangeInvalidatesCache() {
        UserEntity alice = new UserEntity();
        alice.setId(1L);
        alice.setUsername("alice");
        alice.setPassword("old-hash");
        when(userMapper.selectOne(any(Wrapper.class))).thenReturn(alice);
        when(userMapper.selectById(1L)).thenReturn(alice);
        when(encoder.encode("new-pass")).thenReturn("new-hash");
        when(encoder.matches("old-pass", "old-hash")).thenReturn(true);

        authService.findByUsername("alice");
        authService.changePassword(1L, "old-pass", "new-pass");
        authService.findByUsername("alice");

        assertEquals("new-hash", alice.getPassword());
        verify(userMapper, times(2)).selectOne(any(Wrapper.class));
    }
}