package com.aiworker.channel.web.repository;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * Cross-node run lease for one conversation. {@code owner} is the instance id
 * of the node currently allowed to run the conversation's agent turn;
 * {@code lease_until} bounds how long that right survives a crash.
 */
@Data
@TableName("aiworker_chat_run")
public class ChatRunLeaseEntity {

    @TableId(type = IdType.INPUT)
    private String conversationId;

    private String owner;

    private LocalDateTime leaseUntil;

    private String status;

    private LocalDateTime updatedAt;
}