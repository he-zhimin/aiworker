package com.aiworker.channel.feishu;

/**
 * 飞书 webhook 入站鉴权失败（签名缺失/不符、时间戳超出重放窗口、解密失败、
 * verification_token 不符）。控制器映射为 HTTP 401，载荷不再进入路由。
 */
public class FeishuWebhookAuthException extends RuntimeException {

    public FeishuWebhookAuthException(String message) {
        super(message);
    }
}