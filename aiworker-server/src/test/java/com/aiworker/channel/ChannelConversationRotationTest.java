package com.aiworker.channel;

import com.aiworker.channel.model.ChannelConversationStateEntity;
import com.aiworker.channel.repository.ChannelConversationStateMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

/**
 * Pin the conversation-rotation semantics behind /new and the idle
 * auto-new-session option:
 * <ul>
 *   <li>generation 0 keeps the legacy base id (no behaviour change by default);</li>
 *   <li>an idle gap beyond the threshold rotates exactly once;</li>
 *   <li>/new rotates unconditionally and strips a stale {@code ~N} suffix first;</li>
 *   <li>0 hours disables the implicit rotation but not /new;</li>
 *   <li>bases are isolated from each other.</li>
 * </ul>
 */
class ChannelConversationRotationTest {

    private static final long HOUR = 3_600_000L;
    private static final String BASE = "feishu:7:oc_group";

    private ChannelConversationStateMapper mapper;
    private AtomicLong clock;
    private ChannelConversationRotation rotation;

    @BeforeEach
    void setUp() {
        mapper = mock(ChannelConversationStateMapper.class);
        clock = new AtomicLong(Instant.parse("2026-11-27T08:00:00Z").toEpochMilli());
        rotation = new ChannelConversationRotation(mapper, 12, clock::get);
    }

    @Test
    @DisplayName("fresh base without stored state keeps the legacy id")
    void freshBaseKeepsLegacyId() {
        assertEquals(BASE, rotation.active(BASE));
        assertEquals(BASE, rotation.preview(BASE));
        assertEquals(BASE, rotation.onInbound(BASE));
    }

    @Test
    @DisplayName("activity inside the idle window does not rotate")
    void activityInsideWindowDoesNotRotate() {
        rotation.onInbound(BASE);
        clock.addAndGet(11 * HOUR);

        assertEquals(BASE, rotation.preview(BASE));
        assertEquals(BASE, rotation.onInbound(BASE));
        assertEquals(BASE, rotation.active(BASE));
    }

    @Test
    @DisplayName("idle gap beyond the threshold rotates on the next inbound message")
    void idleGapRotates() {
        rotation.onInbound(BASE);
        clock.addAndGet(13 * HOUR);

        assertEquals(BASE + "~1", rotation.preview(BASE));
        assertEquals(BASE + "~1", rotation.onInbound(BASE));
        // Preview is read-only; the authoritative inbound rotated once, not twice.
        assertEquals(BASE + "~1", rotation.active(BASE));
    }

    @Test
    @DisplayName("rotation generation is persisted for restart recovery")
    void rotationIsPersisted() {
        rotation.onInbound(BASE);
        clock.addAndGet(13 * HOUR);
        rotation.onInbound(BASE);

        ArgumentCaptor<ChannelConversationStateEntity> captor =
                ArgumentCaptor.forClass(ChannelConversationStateEntity.class);
        verify(mapper, atLeastOnce()).insert(captor.capture());
        ChannelConversationStateEntity last = captor.getAllValues().get(captor.getAllValues().size() - 1);
        assertEquals(BASE, last.getBaseId());
        assertEquals(1, last.getGeneration());
        assertNotNull(last.getLastActivityTime());
    }

    @Test
    @DisplayName("state restored from the database resumes at the stored generation")
    void restoresGenerationFromDatabase() {
        ChannelConversationStateEntity row = new ChannelConversationStateEntity();
        row.setBaseId(BASE);
        row.setGeneration(2);
        row.setLastActivityTime(LocalDateTime.ofInstant(
                Instant.ofEpochMilli(clock.get()), ZoneId.systemDefault()));
        when(mapper.selectById(anyString())).thenReturn(row);

        assertEquals(BASE + "~2", rotation.active(BASE));
        clock.addAndGet(13 * HOUR);
        assertEquals(BASE + "~3", rotation.onInbound(BASE));
    }

    @Test
    @DisplayName("/new rotates unconditionally and normalises an existing ~N suffix")
    void rotateNormalisesSuffix() {
        assertEquals(BASE + "~1", rotation.rotate(BASE));
        assertEquals(BASE + "~2", rotation.rotate(BASE + "~1"));
        assertEquals(BASE + "~3", rotation.rotate(BASE));
        assertEquals(BASE + "~3", rotation.active(BASE));
    }

    @Test
    @DisplayName("idle-hours 0 disables implicit rotation but keeps /new usable")
    void zeroIdleDisablesImplicitRotation() {
        ChannelConversationRotation disabled = new ChannelConversationRotation(mapper, 0, clock::get);
        disabled.onInbound(BASE);
        clock.addAndGet(100 * HOUR);

        assertEquals(BASE, disabled.preview(BASE));
        assertEquals(BASE, disabled.onInbound(BASE));
        assertEquals(BASE + "~1", disabled.rotate(BASE));
    }

    @Test
    @DisplayName("idle rotation of one base does not affect another")
    void basesAreIsolated() {
        rotation.onInbound(BASE);
        clock.addAndGet(13 * HOUR);

        assertEquals("wecom:7:chat-a", rotation.onInbound("wecom:7:chat-a"));
        assertEquals(BASE + "~1", rotation.onInbound(BASE));
    }

    @Test
    @DisplayName("baseOf strips only a trailing ~<digits> segment")
    void baseOfStripsOnlyGenerationSuffix() {
        assertEquals(BASE, ChannelConversationRotation.baseOf(BASE + "~12"));
        assertEquals(BASE, ChannelConversationRotation.baseOf(BASE));
        assertEquals(BASE + "~x", ChannelConversationRotation.baseOf(BASE + "~x"));
        assertEquals(BASE + "~", ChannelConversationRotation.baseOf(BASE + "~"));
        assertEquals("~1", ChannelConversationRotation.baseOf("~1"));
        assertNull(ChannelConversationRotation.baseOf(null));
    }
}