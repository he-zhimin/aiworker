package com.aiworker.channel.model;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 渠道会话代际状态。
 * <p>
 * 渠道会话 id 过去是确定性的（{@code {channelType}:{channelId}:{chatId|senderId}}），
 * 因此 /new 只能原地清空上下文、空闲再久也延续同一段对话。这里按“基础会话 id”
 * 记录当前代际（generation）与最后活跃时间：
 * <ul>
 *   <li>代际 0 → 使用基础 id 本身；</li>
 *   <li>代际 N ≥ 1 → 使用 {@code 基础id~N}。</li>
 * </ul>
 * 代际只由 {@code ChannelConversationRotation} 写入，会话/消息查询不读这张表。
 *
 * @author aiworker Team
 */
@Data
@TableName("aiworker_channel_conversation_state")
public class ChannelConversationStateEntity {

    /** 基础会话 id（不含代际后缀） */
    @TableId(value = "base_id", type = IdType.INPUT)
    private String baseId;

    /** 当前代际；0 表示沿用基础 id */
    private Integer generation;

    /** 最后一次入站处理时间（用于空闲自动新会话判定） */
    private LocalDateTime lastActivityTime;

    @TableField(fill = FieldFill.INSERT)
    private LocalDateTime createTime;

    @TableField(fill = FieldFill.INSERT_UPDATE)
    private LocalDateTime updateTime;
}