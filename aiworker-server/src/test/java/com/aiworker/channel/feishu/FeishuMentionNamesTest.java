package com.aiworker.channel.feishu;

import com.lark.oapi.service.im.v1.model.MentionEvent;
import com.lark.oapi.service.im.v1.model.UserId;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class FeishuMentionNamesTest {

    @Test
    void sdk_fromMentions_resolvesPlaceholderAndId() {
        MentionEvent mention = MentionEvent.newBuilder()
                .key("@_user_1")
                .name("张三")
                .id(UserId.newBuilder().openId("ou_zhangsan").userId("u_zs").build())
                .build();

        FeishuMentionNames names = FeishuMentionNames.fromSdk(new MentionEvent[]{mention});

        assertEquals("请 @张三 处理", names.resolveInText("请 @_user_1 处理"));
        assertEquals("张三", names.nameForId("ou_zhangsan"));
        assertEquals("张三", names.nameForId("u_zs"));
    }

    @Test
    void sdk_mismatchedKey_fallsBackToOrdinal() {
        // 真实事件里 key 可能不带 @，或与正文占位符不一致 —— 按 mentions 序号兜底
        MentionEvent m1 = MentionEvent.newBuilder()
                .key("mention_0")
                .name("张三")
                .id(UserId.newBuilder().openId("ou_zs").build())
                .build();
        MentionEvent m2 = MentionEvent.newBuilder()
                .key("mention_1")
                .name("李四")
                .id(UserId.newBuilder().openId("ou_ls").build())
                .build();

        FeishuMentionNames names = FeishuMentionNames.fromSdk(new MentionEvent[]{m1, m2});

        assertEquals("请 @张三 和 @李四 处理",
                names.resolveInText("请 @_user_1 和 @_user_2 处理"));
    }

    @Test
    void sdk_keyWithoutAt_stillResolves() {
        MentionEvent mention = MentionEvent.newBuilder()
                .key("_user_1")
                .name("张三")
                .id(UserId.newBuilder().openId("ou_zs").build())
                .build();

        FeishuMentionNames names = FeishuMentionNames.fromSdk(new MentionEvent[]{mention});

        assertEquals("@张三 处理", names.resolveInText("@_user_1 处理"));
    }

    @Test
    void sdk_emptyMentions_returnsEmptyAndKeepsText() {
        FeishuMentionNames names = FeishuMentionNames.fromSdk(null);

        assertEquals("@_user_1 处理", names.resolveInText("@_user_1 处理"));
        assertNull(names.nameForId("ou_x"));
    }

    @Test
    void sdk_mentionWithoutName_isIgnored() {
        MentionEvent mention = MentionEvent.newBuilder()
                .key("@_user_2")
                .id(UserId.newBuilder().openId("ou_lisi").build())
                .build();

        FeishuMentionNames names = FeishuMentionNames.fromSdk(new MentionEvent[]{mention});

        assertEquals("@_user_2 处理", names.resolveInText("@_user_2 处理"));
        assertNull(names.nameForId("ou_lisi"));
    }

    @Test
    void webhook_fromMentions_resolvesPlaceholderAndId() {
        Map<String, Object> mention = Map.of(
                "key", "@_user_3",
                "name", "李四",
                "id", Map.of("open_id", "ou_lisi", "union_id", "on_lisi")
        );

        FeishuMentionNames names = FeishuMentionNames.fromWebhook(List.of(mention));

        assertEquals("@李四 看一下", names.resolveInText("@_user_3 看一下"));
        assertEquals("李四", names.nameForId("ou_lisi"));
        assertEquals("李四", names.nameForId("on_lisi"));
    }

    @Test
    void webhook_originalIdFieldName_isSupported() {
        Map<String, Object> mention = Map.of(
                "key", "@_user_1",
                "name", "张三",
                "id", Map.of("id", "u_zhangsan")
        );

        FeishuMentionNames names = FeishuMentionNames.fromWebhook(List.of(mention));

        assertEquals("张三", names.nameForId("u_zhangsan"));
        assertEquals("@张三 处理", names.resolveInText("@_user_1 处理"));
    }

    @Test
    void webhook_malformedMentions_skippedSafely() {
        FeishuMentionNames names = FeishuMentionNames.fromWebhook(
                List.of("not-a-map", Map.of("key", "@_user_4")));

        assertEquals("@_user_4 看一下", names.resolveInText("@_user_4 看一下"));
    }

    @Test
    void resolvePostAt_placeholder_resolvesToRealName() {
        FeishuMentionNames names = FeishuMentionNames.fromWebhook(List.of(
                Map.of("key", "@_user_5", "name", "王五",
                        "id", Map.of("open_id", "ou_wangwu"))));

        assertEquals("王五", names.resolvePostAt("_user_5", null));
        assertEquals("王五", names.resolvePostAt("@_user_5", null));
        assertEquals("王五", names.resolvePostAt(null, "ou_wangwu"));
        assertEquals("赵六", names.resolvePostAt("赵六", "ou_unknown"));
    }

    @Test
    void resolveInText_multipleMentions_allReplaced() {
        FeishuMentionNames names = FeishuMentionNames.fromWebhook(List.of(
                Map.of("key", "@_user_1", "name", "张三", "id", Map.of("open_id", "ou_zs")),
                Map.of("key", "@_user_2", "name", "李四", "id", Map.of("open_id", "ou_ls"))));

        assertEquals("请 @张三 和 @李四 一起处理",
                names.resolveInText("请 @_user_1 和 @_user_2 一起处理"));
    }

    @Test
    void stripMentionPlaceholders_removesBotAtMentions() {
        // 群里 @机器人只是触发；正文里的 @_user_N 应去掉，提问人由群标签 [@sender] 标识
        FeishuMentionNames names = FeishuMentionNames.fromWebhook(List.of(
                Map.of("key", "@_user_1", "name", "demo助手", "id", Map.of("open_id", "ou_bot"))));

        assertEquals("请帮忙梳理 招标管理生成价格审批的逻辑",
                names.stripMentionPlaceholders("@_user_1 请帮忙梳理 招标管理生成价格审批的逻辑"));
        // 多个占位符也全部去掉
        assertEquals("请处理 一下",
                names.stripMentionPlaceholders("@_user_1 请处理 @_user_2 一下"));
    }

    @Test
    void stripMentionPlaceholders_keepsNormalText() {
        FeishuMentionNames names = FeishuMentionNames.fromWebhook(List.of(
                Map.of("key", "@_user_1", "name", "demo助手", "id", Map.of("open_id", "ou_bot"))));

        assertEquals("请帮忙梳理逻辑", names.stripMentionPlaceholders("请帮忙梳理逻辑"));
        assertNull(names.stripMentionPlaceholders(null));
    }
}
