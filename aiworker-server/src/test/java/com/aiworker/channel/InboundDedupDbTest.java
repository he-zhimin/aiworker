package com.aiworker.channel;

import com.aiworker.channel.model.InboundDedupEntry;
import com.aiworker.channel.repository.InboundDedupMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.TestPropertySource;

import java.time.LocalDateTime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * P2.4 入站去重外置：db store 的跨实例认领语义。
 *
 * <p>用两个 {@link InboundMessageDeduplicator} 实例模拟两个节点共享同一张表：
 * 同一事件只允许一方 claim 成功。随机内存库是项目测试约定，避免命中本地
 * 漂移的 Flyway 历史。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@TestPropertySource(properties = {
        "spring.datasource.url=jdbc:h2:mem:inbound_dedup_${random.uuid};MODE=MySQL;DATABASE_TO_LOWER=TRUE;CASE_INSENSITIVE_IDENTIFIERS=TRUE;DB_CLOSE_DELAY=-1",
        "spring.ai.dashscope.api-key=test-key",
        "spring.main.web-application-type=none",
        "aiworker.jwt.secret=inbound-dedup-it-secret-0123456789",
        "aiworker.channel.dedup.store=db"
})
class InboundDedupDbTest {

    @Autowired
    private InboundMessageDeduplicator primary;

    @Autowired
    private InboundDedupMapper mapper;

    @Autowired
    private ChannelDedupProperties props;

    private InboundMessageDeduplicator secondNode;

    @BeforeEach
    void setUp() {
        mapper.delete(null);
        // 第二个"节点"：同一份配置、同一张表，内存互不相通。
        secondNode = new InboundMessageDeduplicator(props, mapper);
    }

    @Test
    void twoInstancesSharingTableClaimEachEventOnce() {
        assertTrue(primary.claim(7L, "om_msg_1"));
        assertFalse(secondNode.claim(7L, "om_msg_1"), "第二个节点必须拒绝同一条事件");
        assertTrue(secondNode.contains(7L, "om_msg_1"));
        assertEquals(1, primary.size());

        // 未交接给处理就显式归还（如队列满），平台重投仍可被另一节点接纳。
        secondNode.release(7L, "om_msg_1");
        assertTrue(secondNode.claim(7L, "om_msg_1"));
    }

    @Test
    void expiredClaimCanBeTakenOverByConditionalUpdate() {
        InboundDedupEntry stale = new InboundDedupEntry();
        stale.setDedupKey("7:om_msg_old");
        stale.setClaimedAt(LocalDateTime.now().minusMinutes(30));
        mapper.insert(stale);

        assertFalse(primary.contains(7L, "om_msg_old"), "过期的认领不再视为重复");
        assertTrue(secondNode.claim(7L, "om_msg_old"), "过期行应可被接管");
        assertFalse(primary.claim(7L, "om_msg_old"), "接管后原节点再次认领必须失败");

        InboundDedupEntry refreshed = mapper.selectById("7:om_msg_old");
        assertNotNull(refreshed);
        assertTrue(refreshed.getClaimedAt().isAfter(LocalDateTime.now().minusMinutes(1)));
    }

    @Test
    void cleanupDeletesOnlyExpiredRows() {
        InboundDedupEntry stale = new InboundDedupEntry();
        stale.setDedupKey("7:stale");
        stale.setClaimedAt(LocalDateTime.now().minusMinutes(30));
        mapper.insert(stale);

        assertTrue(primary.claim(7L, "fresh"));

        primary.cleanupExpiredDbClaims();

        assertNull(mapper.selectById("7:stale"));
        assertNotNull(mapper.selectById("7:fresh"));
    }

    @Test
    void blankIdentityFailsOpen() {
        assertTrue(primary.claim(7L, "  "));
        assertTrue(primary.claim(7L, null));
        assertEquals(0, primary.size());
    }

    @Test
    void webhookForceDbBypassesMemoryConfig() {
        ChannelDedupProperties memoryProps = new ChannelDedupProperties();
        assertEquals("memory", memoryProps.getStore());
        InboundMessageDeduplicator webhookNode = new InboundMessageDeduplicator(memoryProps, mapper);

        assertTrue(webhookNode.claim(9L, "om_webhook", true));
        assertFalse(secondNode.claim(9L, "om_webhook"),
                "强制 db 的认领必须被另一个 db 节点看见");
        assertNotNull(mapper.selectById("9:om_webhook"));
    }
}