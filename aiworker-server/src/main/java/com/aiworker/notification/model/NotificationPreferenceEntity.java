package com.aiworker.notification.model;

import com.baomidou.mybatisplus.annotation.FieldStrategy;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.Instant;

@Data
@TableName("aiworker_notification_preference")
public class NotificationPreferenceEntity {

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private Long workspaceId;
    private Long userId;
    private String category;
    private Integer muted;
    private String digestMode;

    @TableField(value = "create_time", updateStrategy = FieldStrategy.ALWAYS)
    private Instant createTime;

    @TableField(value = "update_time", updateStrategy = FieldStrategy.ALWAYS)
    private Instant updateTime;
}
