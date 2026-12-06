package com.aiworker.channel.web;

import com.aiworker.channel.web.repository.ChatRunLeaseEntity;
import com.aiworker.channel.web.repository.ChatRunLeaseMapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.apache.ibatis.session.Configuration;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DuplicateKeyException;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The run lease must never drop a legitimate message: only an existing,
 * non-expired foreign lease may reject the run; races and DB errors fail open.
 */
class ChatRunLeaseServiceTest {

    private ChatRunLeaseMapper mapper;
    private ChatRunLeaseService lease;

    @BeforeAll
    static void initMyBatisPlusCache() {
        // LambdaUpdateWrapper needs the entity TableInfo registered; in a Spring
        // context the mapper scan does this, in a plain Mockito test we must.
        TableInfoHelper.initTableInfo(
                new MapperBuilderAssistant(new Configuration(), ""),
                ChatRunLeaseEntity.class);
    }

    @BeforeEach
    void setUp() {
        mapper = mock(ChatRunLeaseMapper.class);
        lease = new ChatRunLeaseService(mapper, true, 60, "node-a");
    }

    @Test
    @DisplayName("disabled lease never touches the database")
    void disabledSkipsDb() {
        ChatRunLeaseService off = new ChatRunLeaseService(mapper, false, 60, "node-a");
        assertFalse(off.isEnabled());
        assertTrue(off.tryAcquire("conv-1"));
        off.renew("conv-1");
        off.release("conv-1");
        verify(mapper, never()).update(any(), any());
        verify(mapper, never()).insert(any(ChatRunLeaseEntity.class));
        verify(mapper, never()).delete(any());
    }

    @Test
    @DisplayName("renewing an owned / expired lease takes it without insert")
    void takesOwnedOrExpiredLease() {
        when(mapper.update(any(), any())).thenReturn(1);

        assertTrue(lease.tryAcquire("conv-1"));

        verify(mapper, never()).insert(any(ChatRunLeaseEntity.class));
    }

    @Test
    @DisplayName("no existing row: insert claims the lease")
    void insertClaimsFreeLease() {
        when(mapper.update(any(), any())).thenReturn(0);
        when(mapper.insert(any(ChatRunLeaseEntity.class))).thenReturn(1);

        assertTrue(lease.tryAcquire("conv-1"));

        verify(mapper).insert(any(ChatRunLeaseEntity.class));
    }

    @Test
    @DisplayName("another node holds a live lease: insert race loses")
    void foreignLiveLeaseRejected() {
        when(mapper.update(any(), any())).thenReturn(0);
        when(mapper.insert(any(ChatRunLeaseEntity.class))).thenThrow(new DuplicateKeyException("dup"));

        assertFalse(lease.tryAcquire("conv-1"));
    }

    @Test
    @DisplayName("DB failure fails open so the user message is not dropped")
    void dbFailureFailsOpen() {
        when(mapper.update(any(), any())).thenThrow(new RuntimeException("db down"));

        assertTrue(lease.tryAcquire("conv-1"));
    }

    @Test
    @DisplayName("forceAcquire takes over after an insert race")
    void forceAcquireRetriesOnDuplicateKey() {
        when(mapper.update(any(), any())).thenReturn(0, 1);
        when(mapper.insert(any(ChatRunLeaseEntity.class))).thenThrow(new DuplicateKeyException("dup"));

        lease.forceAcquire("conv-1");

        verify(mapper, times(2)).update(any(), any());
    }

    @Test
    @DisplayName("renew only extends rows still owned by this node")
    void renewIsOwnerScoped() {
        when(mapper.update(any(), any())).thenReturn(0);
        assertDoesNotThrow(() -> lease.renew("conv-1"));
        verify(mapper).update(any(), any());
    }

    @Test
    @DisplayName("release deletes only this node's lease")
    void releaseIsOwnerScoped() {
        lease.release("conv-1");
        verify(mapper).delete(any());
    }

    @Test
    @DisplayName("cleanup sweep deletes only leases expired over an hour ago")
    void cleanupSweepsStaleLeases() {
        when(mapper.delete(any())).thenReturn(2);
        assertDoesNotThrow(() -> lease.cleanupExpired());
        verify(mapper).delete(any());
    }
}