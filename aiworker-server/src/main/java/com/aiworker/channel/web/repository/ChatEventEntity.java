package com.aiworker.channel.web.repository;

import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * One persisted SSE event. {@code seq} is the same monotonic id the SSE
 * protocol stamps on the wire, so a reconnect can resume with
 * {@code seq > lastEventId} regardless of which node served the original run.
 */
@Data
@TableName("aiworker_chat_event")
public class ChatEventEntity {

    private String conversationId;

    private Long seq;

    private String eventName;

    private String payload;

    private LocalDateTime createdAt;
}