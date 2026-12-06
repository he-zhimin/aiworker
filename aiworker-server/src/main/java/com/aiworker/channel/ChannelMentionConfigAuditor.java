package com.aiworker.channel;

import com.aiworker.channel.model.ChannelEntity;
import com.aiworker.channel.service.ChannelService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * 启动审计：找出显式关闭「群聊必须 @ 机器人」的飞书渠道。
 * <p>
 * {@code require_mention} 默认 true，但存量行可能持久化了 false（早期版本或手工改配置），
 * 表现就是「群里不 @ 也回复」。这里只告警、不改写，避免静默修改线上行为。
 *
 * @author aiworker Team
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ChannelMentionConfigAuditor implements ApplicationRunner {

    private static final String FEISHU = "feishu";

    private final ChannelService channelService;
    private final ObjectMapper objectMapper;

    @Override
    public void run(ApplicationArguments args) {
        List<ChannelEntity> channels;
        try {
            channels = channelService.listChannels();
        } catch (Exception e) {
            log.debug("[channel-audit] Skipped mention config audit: {}", e.getMessage());
            return;
        }
        if (channels == null || channels.isEmpty()) {
            return;
        }

        List<String> disabled = new ArrayList<>();
        for (ChannelEntity channel : channels) {
            if (channel == null || !FEISHU.equalsIgnoreCase(channel.getChannelType())) {
                continue;
            }
            JsonNode config = readConfig(channel.getConfigJson());
            if (config == null) {
                continue;
            }
            JsonNode requireMention = config.get("require_mention");
            if (requireMention != null && requireMention.isBoolean() && !requireMention.asBoolean()) {
                disabled.add(channel.getId() + "/" + channel.getName());
            }
        }

        if (!disabled.isEmpty()) {
            log.warn("[channel-audit] {} Feishu channel(s) explicitly disable require_mention; "
                            + "group messages will be answered without @bot: {}. "
                            + "Set require_mention=true in channel config if this is unintended.",
                    disabled.size(), disabled);
        }
    }

    private JsonNode readConfig(String configJson) {
        if (configJson == null || configJson.isBlank()) {
            return null;
        }
        try {
            return objectMapper.readTree(configJson);
        } catch (Exception e) {
            return null;
        }
    }
}