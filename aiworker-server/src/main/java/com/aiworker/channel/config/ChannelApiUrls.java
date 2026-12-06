package com.aiworker.channel.config;

/**
 * Single place for channel API base URLs.
 * <p>
 * Override a URL with either a JVM system property
 * {@code -Daiworker.channel.api.<key>=...} or an environment variable
 * {@code AIWORKER_CHANNEL_API_<KEY>}. This lets private deployments point a
 * channel at a proxy/gateway without touching adapter code.
 */
public final class ChannelApiUrls {

    private ChannelApiUrls() {}

    public static String feishu(String domain) {
        return "lark".equalsIgnoreCase(domain) ? lark() : feishu();
    }

    public static String feishu() { return base("feishu", "https://open.feishu.cn"); }
    public static String lark() { return base("lark", "https://open.larksuite.com"); }
    public static String dingTalkOapi() { return base("dingtalk.oapi", "https://oapi.dingtalk.com"); }
    public static String dingTalkApi() { return base("dingtalk.api", "https://api.dingtalk.com"); }
    public static String weixin() { return base("weixin", "https://ilinkai.weixin.qq.com"); }
    public static String weixinCdn() { return base("weixin.cdn", "https://novac2c.cdn.weixin.qq.com/c2c"); }
    public static String weixinScan() { return base("weixin.scan", "https://liteapp.weixin.qq.com"); }
    public static String qq() { return base("qq", "https://api.sgroup.qq.com"); }
    public static String qqToken() { return base("qq.token", "https://bots.qq.com"); }
    public static String telegram() { return base("telegram", "https://api.telegram.org"); }
    public static String discord() { return base("discord", "https://discord.com"); }
    public static String wecomCardAction() { return base("wecom.card_action", "https://aiworker.vip"); }

    private static String base(String key, String defaultUrl) {
        String property = "aiworker.channel.api." + key;
        String value = System.getProperty(property);
        if (value == null || value.isBlank()) {
            value = System.getenv(property.replace('.', '_').replace('-', '_').toUpperCase());
        }
        return value == null || value.isBlank() ? defaultUrl : value.strip().replaceAll("/+$", "");
    }
}
