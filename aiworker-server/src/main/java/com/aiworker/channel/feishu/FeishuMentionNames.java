package com.aiworker.channel.feishu;

import com.lark.oapi.service.im.v1.model.MentionEvent;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 从飞书事件的 {@code mentions} 字段直接解析用户真名。
 *
 * <p>飞书在消息 text / post 里用 {@code @_user_1} 这类占位符表示被 @ 的人，
 * 真实显示名就在同一条事件的 mentions 里（key / name / id）。因此把占位符换成真名
 * 不需要调用 Contact API，也不需要昵称缓存。
 *
 * <p>替换策略（按优先级）：
 * <ol>
 *   <li>按 mentions 的 key 精确替换（key 通常就是 {@code @_user_1}）；</li>
 *   <li>剩余的 {@code @_user_N} 按序号映射到 mentions[N-1] 的 name
 *       —— 飞书的 N 就是按 mentions 数组顺序编号的，避免 key 格式差异导致替换落空。</li>
 * </ol>
 *
 * @author aiworker Team
 */
record FeishuMentionNames(Map<String, String> byKey, Map<String, String> byId, List<String> namesInOrder) {

    private static final Pattern USER_PLACEHOLDER = Pattern.compile("@_user_(\\d+)");

    static final FeishuMentionNames EMPTY = new FeishuMentionNames(Map.of(), Map.of(), List.of());

    static FeishuMentionNames fromSdk(MentionEvent[] mentions) {
        if (mentions == null || mentions.length == 0) return EMPTY;

        Map<String, String> keys = new HashMap<>();
        Map<String, String> ids = new HashMap<>();
        List<String> ordered = new ArrayList<>();
        for (MentionEvent mention : mentions) {
            if (mention == null) continue;
            String name = mention.getName();
            if (name == null || name.isBlank()) {
                ordered.add(""); // 保持序号对齐（List.copyOf 不接受 null）
                continue;
            }
            String trimmed = name.trim();
            ordered.add(trimmed);

            if (mention.getKey() != null && !mention.getKey().isBlank()) {
                keys.put(normalizeKey(mention.getKey()), trimmed);
            }
            var id = mention.getId();
            if (id != null) {
                putIfPresent(ids, id.getOpenId(), trimmed);
                putIfPresent(ids, id.getUserId(), trimmed);
                putIfPresent(ids, id.getUnionId(), trimmed);
            }
        }
        return new FeishuMentionNames(Map.copyOf(keys), Map.copyOf(ids), List.copyOf(ordered));
    }

    @SuppressWarnings("unchecked")
    static FeishuMentionNames fromWebhook(Object mentionsObj) {
        if (!(mentionsObj instanceof java.util.List<?> list) || list.isEmpty()) return EMPTY;

        Map<String, String> keys = new HashMap<>();
        Map<String, String> ids = new HashMap<>();
        List<String> ordered = new ArrayList<>();
        for (Object item : list) {
            if (!(item instanceof Map<?, ?> map)) {
                ordered.add("");
                continue;
            }
            String name = asString(map.get("name"));
            if (name == null || name.isBlank()) {
                ordered.add("");
                continue;
            }
            String trimmed = name.trim();
            ordered.add(trimmed);

            String key = asString(map.get("key"));
            if (key != null && !key.isBlank()) {
                keys.put(normalizeKey(key), trimmed);
            }
            Object idObj = map.get("id");
            if (idObj instanceof Map<?, ?> idMap) {
                putIfPresent(ids, asString(idMap.get("open_id")), trimmed);
                // 飞书事件里用户 ID 字段名是 "id"（SDK 才映射为 userId），webhook payload 按原样保留
                putIfPresent(ids, asString(idMap.get("id")), trimmed);
                putIfPresent(ids, asString(idMap.get("user_id")), trimmed);
                putIfPresent(ids, asString(idMap.get("union_id")), trimmed);
            }
        }
        return new FeishuMentionNames(Map.copyOf(keys), Map.copyOf(ids), List.copyOf(ordered));
    }

    /**
     * 移除消息文本里用于 @机器人的 {@code @_user_N} 占位符。
     *
     * <p>飞书群里 @机器人只是触发方式，正文里那个 @ 对阅读没有意义（它指向机器人自己）。
     * 提问人由群标签 {@code [@发送者]} 统一标识：用户 A 提问显示 {@code [@用户A]}，
     * 用户 B 提问显示 {@code [@用户B]}。因此这里直接去掉占位符，避免与群标签重复。
     */
    String stripMentionPlaceholders(String text) {
        if (text == null || text.isBlank()) return text;
        return USER_PLACEHOLDER.matcher(text)
                .replaceAll("")
                .replaceAll("[ \\t]{2,}", " ")
                .trim();
    }

    /** 把消息文本里的 {@code @_user_N} 替换成 {@code @真名}（单次扫描，避免重复替换）。 */
    String resolveInText(String text) {
        if (text == null || text.isBlank()) return text;

        Matcher matcher = USER_PLACEHOLDER.matcher(text);
        StringBuilder sb = new StringBuilder();
        int last = 0;
        while (matcher.find()) {
            String placeholder = matcher.group();       // @_user_N
            String name = byKey.get(placeholder);        // 先按 key 精确匹配
            if ((name == null || name.isBlank()) && namesInOrder.size() > 0) {
                // key 不匹配时按序号兜底：_user_N → mentions[N-1]
                try {
                    int index = Integer.parseInt(matcher.group(1)) - 1;
                    if (index >= 0 && index < namesInOrder.size()) {
                        name = namesInOrder.get(index);
                    }
                } catch (NumberFormatException ignored) {
                }
            }
            if (name == null || name.isBlank()) continue; // 找不到名字则保留原占位符

            sb.append(text, last, matcher.start()).append("@").append(name);
            last = matcher.end();
        }
        if (last == 0) return text; // 没有可替换项
        sb.append(text.substring(last));
        return sb.toString();
    }

    /** post 富文本的 at 节点：user_name 是占位符时解析成真名，否则原样返回。 */
    String resolvePostAt(String userName, String userId) {
        if (userName != null && !userName.isBlank() && !isPlaceholder(userName)) {
            return userName;
        }
        if (userName != null && !userName.isBlank()) {
            String resolved = byKey.get(normalizeKey(userName));
            if (resolved == null) resolved = byKey.get(stripAt(userName));
            if (resolved != null && !resolved.isBlank()) return resolved;
        }
        if (userId != null && !userId.isBlank()) {
            String resolved = byId.get(userId);
            if (resolved != null && !resolved.isBlank()) return resolved;
        }
        return userName != null && !userName.isBlank() ? userName : userId;
    }

    /** 发送者 id → 真名；mentions 里没有该人时返回 null。 */
    String nameForId(String id) {
        if (id == null || id.isBlank()) return null;
        String resolved = byId.get(id);
        return resolved != null && !resolved.isBlank() ? resolved : null;
    }

    private static boolean isPlaceholder(String s) {
        return s.startsWith("_user_") || s.startsWith("@_user_");
    }

    private static String normalizeKey(String key) {
        return key.startsWith("@") ? key : "@" + key;
    }

    private static String stripAt(String key) {
        return key.startsWith("@") ? key.substring(1) : key;
    }

    private static void putIfPresent(Map<String, String> map, String key, String value) {
        if (key != null && !key.isBlank()) map.put(key, value);
    }

    private static String asString(Object value) {
        return value instanceof String s ? s : null;
    }
}
