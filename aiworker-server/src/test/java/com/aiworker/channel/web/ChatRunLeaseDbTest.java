package com.aiworker.channel.web;

import com.aiworker.channel.web.repository.ChatRunLeaseEntity;
import com.aiworker.channel.web.repository.ChatRunLeaseMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.TestPropertySource;

import java.time.LocalDateTime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * P4.2 运行租约：在真实 H2 上验证 V196 建表与条件 UPDATE 语义（抢占、排除、
 * 过期接管、释放），这些正是 Mockito 单测覆盖不到的 SQL 行为。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@TestPropertySource(properties = {
        "spring.datasource.url=jdbc:h2:mem:chat_run_lease_${random.uuid};MODE=MySQL;DATABASE_TO_LOWER=TRUE;CASE_INSENSITIVE_IDENTIFIERS=TRUE;DB_CLOSE_DELAY=-1",
        "spring.ai.dashscope.api-key=test-key",
        "spring.main.web-application-type=none",
        "aiworker.jwt.secret=chat-run-lease-it-secret-0123456789"
})
class ChatRunLeaseDbTest {

    @Autowired
    private ChatRunLeaseMapper mapper;

    private ChatRunLeaseService nodeA;
    private ChatRunLeaseService nodeB;

    @BeforeEach
    void setUp() {
        mapper.delete(null);
        nodeA = new ChatRunLeaseService(mapper, true, 60, "node-a");
        nodeB = new ChatRunLeaseService(mapper, true, 60, "node-b");
    }

    @Test
    @DisplayName("one live owner at a time; release hands the conversation over")
    void exclusiveOwnershipAndRelease() {
        assertTrue(nodeA.tryAcquire("conv-1"));
        assertFalse(nodeB.tryAcquire("conv-1"), "node-b must not steal a live lease");

        // Renewal keeps node-a's lease live and still excludes node-b.
        nodeA.renew("conv-1");
        assertFalse(nodeB.tryAcquire("conv-1"));

        nodeA.release("conv-1");
        assertTrue(nodeB.tryAcquire("conv-1"));
        assertEquals("node-b", mapper.selectById("conv-1").getOwner());
    }

    @Test
    @DisplayName("expired lease is taken over by the next node")
    void expiredLeaseTakeover() {
        insertLease("conv-2", "node-a", LocalDateTime.now().minusMinutes(5));

        assertTrue(nodeB.tryAcquire("conv-2"));
        assertEquals("node-b", mapper.selectById("conv-2").getOwner());
    }

    @Test
    @DisplayName("release only deletes the caller's own lease")
    void releaseIsOwnerScoped() {
        assertTrue(nodeA.tryAcquire("conv-3"));

        nodeB.release("conv-3");

        ChatRunLeaseEntity row = mapper.selectById("conv-3");
        assertEquals("node-a", row.getOwner());
    }

    @Test
    @DisplayName("cleanup sweeps only leases expired over an hour ago")
    void cleanupSweepsOnlyStaleLeases() {
        insertLease("conv-stale", "node-a", LocalDateTime.now().minusHours(2));
        insertLease("conv-recent", "node-a", LocalDateTime.now().minusMinutes(10));

        nodeA.cleanupExpired();

        assertNull(mapper.selectById("conv-stale"));
        assertEquals("node-a", mapper.selectById("conv-recent").getOwner());
    }

    private void insertLease(String conversationId, String owner, LocalDateTime leaseUntil) {
        ChatRunLeaseEntity row = new ChatRunLeaseEntity();
        row.setConversationId(conversationId);
        row.setOwner(owner);
        row.setLeaseUntil(leaseUntil);
        row.setStatus("running");
        row.setUpdatedAt(LocalDateTime.now());
        mapper.insert(row);
    }
}