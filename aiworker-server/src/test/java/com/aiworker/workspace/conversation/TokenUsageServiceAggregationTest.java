package com.aiworker.workspace.conversation;

import com.aiworker.workspace.conversation.model.MessageEntity;
import com.aiworker.workspace.conversation.repository.MessageMapper;
import com.aiworker.workspace.conversation.vo.TokenUsageSummaryVO;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.LocalDateTime;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 验证 usage 统计的 SQL 聚合在 H2 上可用（GROUP BY 模型 + CAST(create_time AS DATE)），
 * 且过滤条件与旧的内存聚合一致：只看 assistant、有 token 数据的消息。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
// 独立随机内存库：本地 ./data/aiworker 开发库的 Flyway 历史早已漂移，
// 直接复用会让测试因 checksum mismatch 无法启动上下文。
@TestPropertySource(properties = {
        "spring.datasource.url=jdbc:h2:mem:token_usage_agg_${random.uuid};MODE=MySQL;DATABASE_TO_LOWER=TRUE;CASE_INSENSITIVE_IDENTIFIERS=TRUE;DB_CLOSE_DELAY=-1",
        "spring.ai.dashscope.api-key=test-key",
        "spring.main.web-application-type=none",
        "aiworker.jwt.secret=token-usage-it-secret-0123456789"
})
@Transactional
class TokenUsageServiceAggregationTest {

    private static final String PROVIDER = "it-provider";
    private static final String MODEL = "it-model";

    @Autowired private TokenUsageService service;
    @Autowired private MessageMapper messageMapper;

    private void insert(String role, Integer prompt, Integer completion, Integer cacheRead,
                        LocalDateTime createTime, String provider, String model) {
        MessageEntity m = new MessageEntity();
        m.setConversationId("it-usage-conv");
        m.setRole(role);
        m.setContent("x");
        m.setStatus("completed");
        m.setPromptTokens(prompt);
        m.setCompletionTokens(completion);
        m.setCacheReadTokens(cacheRead);
        m.setRuntimeProvider(provider);
        m.setRuntimeModel(model);
        m.setCreateTime(createTime);
        m.setUpdateTime(createTime);
        messageMapper.insert(m);
    }

    @Test
    void aggregatesByModelAndDate() {
        LocalDateTime yesterday = LocalDateTime.now().minusDays(1);
        LocalDateTime today = LocalDateTime.now().minusMinutes(1);

        insert("assistant", 10, 5, 2, yesterday, PROVIDER, MODEL);
        insert("assistant", 20, 7, 3, today, PROVIDER, MODEL);
        // 无 token 数据 → 被过滤
        insert("assistant", null, null, null, today, PROVIDER, MODEL);
        // 非 assistant → 被过滤
        insert("user", 100, 0, 0, today, PROVIDER, MODEL);

        TokenUsageSummaryVO summary = service.getSummary(
                LocalDate.now().minusDays(3), LocalDate.now(), MODEL, PROVIDER);

        assertEquals(30, summary.getTotalPromptTokens());
        assertEquals(12, summary.getTotalCompletionTokens());
        assertEquals(5, summary.getTotalCacheReadTokens());
        assertEquals(2, summary.getTotalMessages());
        assertEquals(1, summary.getByModel().size());
        assertEquals(MODEL, summary.getByModel().get(0).getRuntimeModel());
        assertEquals(PROVIDER, summary.getByModel().get(0).getRuntimeProvider());
        assertEquals(2, summary.getByModel().get(0).getMessageCount());
        assertEquals(2, summary.getByDate().size());
        assertTrue(summary.getByDate().get(0).getDate().compareTo(summary.getByDate().get(1).getDate()) < 0);
    }
}