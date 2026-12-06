package com.aiworker.channel.feishu;

import com.aiworker.channel.ChannelMessageRouter;
import com.aiworker.channel.model.ChannelEntity;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.lang.reflect.Method;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 飞书引用消息摘要：确保接口返回的“升级客户端”降级文案不会冒充真实引用正文。
 */
class FeishuQuoteContextTest {

    private FeishuChannelAdapter adapter;
    private Method summarize;

    @BeforeEach
    void setUp() throws Exception {
        ChannelEntity channel = new ChannelEntity();
        channel.setId(1L);
        channel.setChannelType("feishu");
        channel.setConfigJson("{\"app_id\":\"app\",\"app_secret\":\"secret\"}");
        adapter = new FeishuChannelAdapter(
                channel, Mockito.mock(ChannelMessageRouter.class), new ObjectMapper());
        summarize = FeishuChannelAdapter.class.getDeclaredMethod(
                "summarizeQuotedContent", String.class, String.class);
        summarize.setAccessible(true);
    }

    private String invoke(String msgType, String contentJson) throws Exception {
        return (String) summarize.invoke(adapter, msgType, contentJson);
    }

    @Test
    @DisplayName("普通文本引用保持原样")
    void normalTextQuote() throws Exception {
        assertEquals("预约单明细", invoke("text", "{\"text\":\"预约单明细\"}"));
    }

    @Test
    @DisplayName("客户端升级占位文案不再当作引用正文")
    void placeholderTextQuote() throws Exception {
        String result = invoke("text", "{\"text\":\"请升级至最新版本客户端，以查看内容\"}");

        assertFalse(result.contains("请升级"));
        assertTrue(result.contains("未返回正文"));
    }

    @Test
    @DisplayName("富文本引用跳过占位片段并提取后续真实文本")
    void postQuoteSkipsPlaceholder() throws Exception {
        String content = "{\"zh_cn\":{\"title\":\"\",\"content\":[["
                + "{\"tag\":\"text\",\"text\":\"请升级至最新版本客户端，以查看内容\"},"
                + "{\"tag\":\"text\",\"text\":\"外箱托盘限制条件\"}]]}}";

        String result = invoke("post", content);

        assertTrue(result.contains("外箱托盘限制条件"));
        assertFalse(result.contains("请升级"));
    }

    @Test
    @DisplayName("富文本只有占位文案时返回明确的不可读占位")
    void postQuoteOnlyPlaceholder() throws Exception {
        String content = "{\"zh_cn\":{\"title\":\"\",\"content\":[["
                + "{\"tag\":\"text\",\"text\":\"请升级至最新版本客户端，以查看内容\"}]]}}";

        String result = invoke("post", content);

        assertFalse(result.contains("请升级"));
        assertTrue(result.contains("未返回正文"));
    }

    @Test
    @DisplayName("卡片正文里的占位文案被忽略")
    void interactiveQuoteSkipsPlaceholder() throws Exception {
        String content = "{\"schema\":\"2.0\",\"body\":{\"elements\":["
                + "{\"tag\":\"markdown\",\"content\":\"请升级至最新版本客户端，以查看内容\"}]}}";

        assertEquals("[卡片消息]", invoke("interactive", content));
    }

    @Test
    @DisplayName("卡片真实正文仍可提取")
    void interactiveQuoteKeepsRealText() throws Exception {
        String content = "{\"schema\":\"2.0\",\"body\":{\"elements\":["
                + "{\"tag\":\"markdown\",\"content\":\"预约单详情\"}]}}";

        assertEquals("预约单详情", invoke("interactive", content));
    }
}
