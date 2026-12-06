package com.aiworker.channel.feishu;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.lark.oapi.Client;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Flux;
import com.aiworker.agent.AgentService.StreamDelta;
import com.aiworker.agent.ContentKind;
import com.aiworker.channel.ChannelMessage;
import com.aiworker.channel.ChannelMessageRouter;
import com.aiworker.channel.model.ChannelEntity;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** End-to-end stream rendering at the Feishu adapter/CardKit boundary. */
class FeishuProcessStreamTest {

    private static final class RecordingManager extends FeishuStreamingCardManager {
        final List<String> snapshots = new CopyOnWriteArrayList<>();
        volatile boolean failCompletedSnapshots;
        volatile boolean failErrorSnapshots;
        volatile boolean failClose;
        volatile boolean failReply;
        volatile String replyToMessageId;
        volatile int normalSendCount;

        RecordingManager(FeishuClientFactory factory, ObjectMapper mapper) {
            super(factory, mapper);
        }

        @Override protected String sdkCreateCard(Client client, String initialText) { return "card_1"; }
        @Override protected String sdkSendInteractiveMessage(Client client, String receiveIdType,
                                                              String receiveId, String cardId) {
            normalSendCount++;
            return "msg_1";
        }
        @Override protected String sdkReplyInteractiveMessage(Client client, String cardId,
                                                               String replyToMessageId) {
            this.replyToMessageId = replyToMessageId;
            return failReply ? null : "msg_reply_1";
        }
        @Override protected void sdkPushElementContent(Client client, String cardId, String elementId,
                                                        String content, int sequence) {
            if (failCompletedSnapshots && content.contains("✅ 已完成")) {
                throw new IllegalStateException("simulated final update failure");
            }
            if (failErrorSnapshots && content.contains("⚠️")) {
                throw new IllegalStateException("simulated error update failure");
            }
            snapshots.add(content);
        }
        @Override protected void sdkCloseStreamingMode(Client client, String cardId, int sequence,
                                                        String summary) {
            if (failClose) throw new IllegalStateException("simulated close failure");
        }
        @Override protected void sleepMillis(long millis) {}
    }

    private static final class RecordingAdapter extends FeishuChannelAdapter {
        final List<String> fallbackMessages = new CopyOnWriteArrayList<>();
        final List<String> replyTexts = new CopyOnWriteArrayList<>();
        final List<String> normalTexts = new CopyOnWriteArrayList<>();
        volatile boolean failTextReply;

        RecordingAdapter(ChannelEntity entity, ObjectMapper mapper, RecordingManager manager) {
            super(entity, mock(ChannelMessageRouter.class), mapper, null, null, manager);
            try {
                java.lang.reflect.Field httpClient = FeishuChannelAdapter.class.getDeclaredField("httpClient");
                httpClient.setAccessible(true);
                httpClient.set(this, java.net.http.HttpClient.newHttpClient());
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException(e);
            }
        }

        @Override void ensureTokenValid() {}

        @Override public void sendMessage(String targetId, String content) {
            fallbackMessages.add(content);
        }

        @Override protected boolean sendTextReplyNow(String targetId, String content,
                                                     String replyToMessageId) {
            replyTexts.add(replyToMessageId + "|" + content);
            return !failTextReply;
        }

        @Override protected void sendTextNow(String targetId, String content) {
            normalTexts.add(content);
        }
    }

    @Test
    @DisplayName("default Feishu card shows a filtered execution trace and final answer")
    void defaultTraceShowsGenericToolsWithoutRawThinking() {
        Fixture f = fixture("{}");
        Flux<StreamDelta> stream = Flux.just(
                new StreamDelta(null, "内部推理文本"),
                StreamDelta.event("tool_call_started",
                        Map.of("toolCallId", "c1", "toolName", "get_time")),
                StreamDelta.event("tool_call_completed",
                        Map.of("toolCallId", "c1", "toolName", "get_time", "success", true)),
                new StreamDelta("现在是下午三点。", null));

        assertEquals("现在是下午三点。", f.adapter.processStream(stream, inbound(), "feishu:test"));

        String finalCard = f.manager.snapshots.get(f.manager.snapshots.size() - 1);
        assertTrue(finalCard.contains("执行轨迹"));
        assertTrue(finalCard.contains("已执行 1 项工具"));
        assertTrue(finalCard.contains("现在是下午三点。"));
        assertFalse(finalCard.contains("get_time"), "default tool filter must hide tool identity");
        assertFalse(finalCard.contains("内部推理文本"), "default thinking filter must hide raw thinking");
    }

    @Test
    @DisplayName("Feishu card honors unfiltered thinking and tool-detail settings")
    void unfilteredTraceShowsThinkingAndToolName() {
        Fixture f = fixture("{\"filter_thinking\":false,\"filter_tool_messages\":false}");
        Flux<StreamDelta> stream = Flux.just(
                new StreamDelta(null, "先读取当前时间"),
                StreamDelta.event("tool_call_started",
                        Map.of("toolCallId", "c1", "toolName", "get_time")),
                StreamDelta.event("tool_call_completed",
                        Map.of("toolCallId", "c1", "toolName", "get_time", "success", true)),
                new StreamDelta("完成。", null));

        f.adapter.processStream(stream, inbound(), "feishu:test");

        String finalCard = f.manager.snapshots.get(f.manager.snapshots.size() - 1);
        assertTrue(finalCard.contains("先读取当前时间"));
        assertTrue(finalCard.contains("get_time"));
        assertTrue(finalCard.contains("完成。"));
    }

    @Test
    @DisplayName("pre-tool rehearsal remains live but is removed from the completed Feishu card")
    void provisionalNarrationDoesNotBecomePermanent() {
        Fixture f = fixture("{}");
        Flux<StreamDelta> stream = Flux.just(
                StreamDelta.segmentOnly("预测温度是 29 度。", null, ContentKind.PRE_TOOL_NARRATION),
                StreamDelta.event("tool_call_started",
                        Map.of("toolCallId", "c1", "toolName", "query_env")),
                StreamDelta.event("tool_call_completed",
                        Map.of("toolCallId", "c1", "toolName", "query_env", "success", true)),
                new StreamDelta("接口没有返回环境数据。", null));

        f.adapter.processStream(stream, inbound(), "feishu:test");

        assertTrue(f.manager.snapshots.stream().anyMatch(s -> s.contains("预测温度是 29 度")),
                "provisional narration should be visible while work is in progress");
        String finalCard = f.manager.snapshots.get(f.manager.snapshots.size() - 1);
        assertFalse(finalCard.contains("29 度"), "superseded rehearsal must not survive completion");
        assertTrue(finalCard.contains("接口没有返回环境数据"));
    }

    @Test
    @DisplayName("execution trace is presentation-only and an empty turn stays empty for persistence")
    void emptyTurnDoesNotPersistTrace() {
        Fixture f = fixture("{}");
        Flux<StreamDelta> stream = Flux.just(
                StreamDelta.event("tool_call_started",
                        Map.of("toolCallId", "c1", "toolName", "approval_tool")),
                StreamDelta.event("tool_approval_requested", Map.of("toolCallId", "c1")));

        assertEquals("", f.adapter.processStream(stream, inbound(), "feishu:test"),
                "the router must never persist the rendered execution trace as assistant content");
        String finalCard = f.manager.snapshots.get(f.manager.snapshots.size() - 1);
        assertTrue(finalCard.contains("等待工具审批"));
    }

    @Test
    @DisplayName("failed terminal CardKit update falls back to a regular Feishu message")
    void failedFinalCardUpdateFallsBackToRegularMessage() {
        Fixture f = fixture("{}");
        f.manager.failCompletedSnapshots = true;

        assertEquals("最终答案", f.adapter.processStream(
                Flux.just(new StreamDelta("最终答案", null)), inbound(), "feishu:test"));

        assertEquals(1, f.adapter.fallbackMessages.size());
        assertTrue(f.adapter.fallbackMessages.get(0).contains("最终答案"));
    }

    @Test
    @DisplayName("failed streaming close also falls back after retry")
    void failedStreamingCloseFallsBackToRegularMessage() {
        Fixture f = fixture("{}");
        f.manager.failClose = true;

        f.adapter.processStream(Flux.just(new StreamDelta("最终答案", null)),
                inbound(), "feishu:test");

        assertEquals(1, f.adapter.fallbackMessages.size());
        assertTrue(f.adapter.fallbackMessages.get(0).contains("最终答案"));
    }

    @Test
    @DisplayName("failed error-card update also sends a regular error fallback")
    void failedErrorCardUpdateFallsBackToRegularMessage() {
        Fixture f = fixture("{}");
        f.manager.failErrorSnapshots = true;
        Flux<StreamDelta> stream = Flux.concat(
                Flux.just(new StreamDelta("部分回答", null)),
                Flux.error(new IllegalStateException("upstream failed")));

        String result = f.adapter.processStream(stream, inbound(), "feishu:test");

        assertTrue(result.startsWith("[错误]"));
        assertEquals(1, f.adapter.fallbackMessages.size());
        assertTrue(f.adapter.fallbackMessages.get(0).contains("upstream failed"));
    }

    @Test
    @DisplayName("streaming card quotes the quoted original message when available")
    void streamingCardQuotesParentMessage() {
        Fixture f = fixture("{}");
        ChannelMessage inbound = ChannelMessage.builder()
                .channelType("feishu")
                .senderId("ou_user")
                .replyToken("oc_chat")
                .messageId("om_inbound")
                .replyToMessageId("om_parent")
                .content("hi")
                .build();

        f.adapter.processStream(Flux.just(new StreamDelta("答案", null)), inbound, "feishu:test");

        assertEquals("om_parent", f.manager.replyToMessageId);
        assertEquals(0, f.manager.normalSendCount);
    }

    @Test
    @DisplayName("streaming card quotes the current inbound message when there is no parent")
    void streamingCardQuotesCurrentMessage() {
        Fixture f = fixture("{}");

        f.adapter.processStream(Flux.just(new StreamDelta("答案", null)), inbound(), "feishu:test");

        assertEquals("om_inbound", f.manager.replyToMessageId);
        assertEquals(0, f.manager.normalSendCount);
    }

    @Test
    @DisplayName("failed streaming card quote falls back to a normal card delivery")
    void failedCardQuoteFallsBackToNormalCard() {
        Fixture f = fixture("{}");
        f.manager.failReply = true;

        f.adapter.processStream(Flux.just(new StreamDelta("答案", null)), inbound(), "feishu:test");

        assertEquals(1, f.manager.normalSendCount);
        assertTrue(f.manager.snapshots.get(f.manager.snapshots.size() - 1).contains("答案"));
    }

    @Test
    @DisplayName("text streaming fallback quotes only the first text chunk")
    void textFallbackQuotesOnlyFirstChunk() throws Exception {
        Fixture f = fixture("{\"card_streaming_enabled\":false}");
        java.lang.reflect.Field maxChars = FeishuChannelAdapter.class.getDeclaredField("MAX_TEXT_MESSAGE_CHARS");
        maxChars.setAccessible(true);
        int limit = maxChars.getInt(null);
        String answer = "x".repeat(limit + 20);

        f.adapter.processStream(Flux.just(new StreamDelta(answer, null)), inbound(), "feishu:test");

        assertEquals(1, f.adapter.replyTexts.size());
        assertEquals("om_inbound|" + "x".repeat(limit), f.adapter.replyTexts.get(0));
        assertEquals(1, f.adapter.normalTexts.size());
        assertEquals("x".repeat(20), f.adapter.normalTexts.get(0));
    }

    @Test
    @DisplayName("failed text quote falls back to a normal text message")
    void failedTextQuoteFallsBackToNormalText() {
        Fixture f = fixture("{\"card_streaming_enabled\":false}");
        f.adapter.failTextReply = true;

        f.adapter.processStream(Flux.just(new StreamDelta("答案", null)), inbound(), "feishu:test");

        assertEquals(1, f.adapter.replyTexts.size());
        assertEquals(List.of("答案"), f.adapter.normalTexts);
    }

    @Test
    @DisplayName("Feishu API-level quote rejection is reported so normal sending can proceed")
    void apiLevelQuoteFailureReturnsFalse() throws Exception {
        java.net.http.HttpResponse<String> response = mock(java.net.http.HttpResponse.class);
        when(response.statusCode()).thenReturn(200);
        when(response.body()).thenReturn("{\"code\":230001,\"msg\":\"message not found\"}");

        ChannelEntity entity = new ChannelEntity();
        entity.setId(1L);
        entity.setChannelType("feishu");
        entity.setConfigJson("{}");
        FeishuChannelAdapter adapter = new FeishuChannelAdapter(
                entity, mock(ChannelMessageRouter.class), new ObjectMapper(), null, null, null);

        assertFalse(adapter.replySucceeded(response));
    }

    private static ChannelMessage inbound() {
        return ChannelMessage.builder()
                .channelType("feishu")
                .senderId("ou_user")
                .replyToken("oc_chat")
                .messageId("om_inbound")
                .content("hi")
                .build();
    }

    private static Fixture fixture(String configJson) {
        ObjectMapper mapper = new ObjectMapper();
        FeishuClientFactory factory = mock(FeishuClientFactory.class);
        when(factory.client(anyLong())).thenReturn(mock(Client.class));
        when(factory.client(any())).thenReturn(mock(Client.class));
        RecordingManager manager = new RecordingManager(factory, mapper);

        ChannelEntity entity = new ChannelEntity();
        entity.setId(1L);
        entity.setChannelType("feishu");
        entity.setConfigJson(configJson);
        RecordingAdapter adapter = new RecordingAdapter(entity, mapper, manager);
        return new Fixture(adapter, manager);
    }

    private record Fixture(RecordingAdapter adapter, RecordingManager manager) {}
}
