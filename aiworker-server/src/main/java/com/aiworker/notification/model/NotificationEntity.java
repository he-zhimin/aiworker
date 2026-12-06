package com.aiworker.notification.model;

import com.baomidou.mybatisplus.annotation.FieldStrategy;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.Instant;

@Data
@TableName("aiworker_notification")
public class NotificationEntity {

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private Long workspaceId;
    private Long userId;
    private String category;
    private String severity;
    private String title;
    private String body;
    private String resourceType;
    private String resourceId;
    private String dedupeKey;
    private String status;

    @TableField(value = "create_time", updateStrategy = FieldStrategy.ALWAYS)
    private Instant createTime;

    @TableField(value = "read_at", updateStrategy = FieldStrategy.ALWAYS)
    private Instant readAt;

    @TableField(value = "expires_at", updateStrategy = FieldStrategy.ALWAYS)
    private Instant expiresAt;

    @TableField(value = "update_time", updateStrategy = FieldStrategy.ALWAYS)
    private Instant updateTime;
}
