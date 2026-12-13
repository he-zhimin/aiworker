package com.aiworker.channel;

import java.util.Locale;

/**
 * 「本回复针对哪条消息」的引用信息。
 * <p>
 * 每个渠道的外发消息都应携带它，让用户能辨认回答对应哪条提问：
 * <ul>
 *   <li>有原生回复能力的渠道（飞书 reply API、Telegram reply_to_message_id、
 *       Slack thread、企业微信 frame 回复、QQ msg_id）用 {@link #messageId()}
 *       建立平台级引用关系；</li>
 *   <li>其余渠道用 {@link #quotePrefix()} 在正文前加一行「回复某某：「原消息摘要」」。</li>
 * </ul>
 *
 * @param messageId  被回复消息的平台 ID（可能为 null，表示该渠道没有消息 ID）
 * @param excerpt    被回复消息的单行摘要（可能为 null，例如原始消息只有图片）
 * @param senderName 被回复消息的发送者昵称（可能为 null）
 */
public record ReplyReference(String messageId, String excerpt, String senderName) {

    /** 摘要最长字符数，避免引用行喧宾夺主。 */
    private static final int MAX_EXCERPT_CHARS = 60;

    /**
     * 从入站消息提取引用信息；入站消息为空或没有任何可展示内容时返回 {@code null}。
     */
    public static ReplyReference from(ChannelMessage message) {
        if (message == null) {
            return null;
        }
        // 用户主动「引用」了某条消息时优先挂到被引用的那条上（与飞书既有行为一致），
        // 否则引用这条入站消息本身。
        String messageId = blankToNull(message.getReplyToMessageId());
        if (messageId == null) {
            messageId = blankToNull(message.getMessageId());
        }
        String excerpt = excerptOf(message);
        if (messageId == null && excerpt == null) {
            return null;
        }
        return new ReplyReference(messageId, excerpt, blankToNull(message.getSenderName()));
    }

    /**
     * 纯文本引用前缀：{@code 回复 @某某：「原消息摘要」} 后跟一个空行。
     * <p>
     * 不用 Markdown 引用语法（{@code > }），因为微信等渠道按纯文本渲染，
     * 会原样显示 {@code >}；纯文字在 Markdown / 纯文本渠道都可读。
     *
     * @return 前缀文本；摘要缺失时返回 null（无内容可引用）
     */
    public String quotePrefix() {
        if (excerpt == null || excerpt.isBlank()) {
            return null;
        }
        String who = senderName == null ? "" : " @" + senderName;
        return "回复" + who + "：「" + excerpt + "」\n\n";
    }

    private static String excerptOf(ChannelMessage message) {
        String text = message.getContent();
        if (text != null && !text.isBlank()) {
            String flattened = text.replaceAll("\\s+", " ").trim();
            if (flattened.length() > MAX_EXCERPT_CHARS) {
                flattened = flattened.substring(0, MAX_EXCERPT_CHARS) + "…";
            }
            return flattened;
        }
        // 纯媒体消息没有文本，用类型占位描述，避免引用行完全缺失。
        String type = message.getContentType();
        if (type == null || "text".equalsIgnoreCase(type)) {
            return null;
        }
        return switch (type.toLowerCase(Locale.ROOT)) {
            case "image" -> "[图片]";
            case "file" -> "[文件]";
            case "audio", "voice" -> "[语音]";
            case "video" -> "[视频]";
            default -> null;
        };
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }
}
