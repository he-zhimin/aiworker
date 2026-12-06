package com.aiworker.system.model;

import com.baomidou.mybatisplus.annotation.FieldStrategy;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.Instant;

/** Operator-recorded install / upgrade / rollback / migration event. */
@Data
@TableName("aiworker_system_lifecycle_event")
public class SystemLifecycleEventEntity {

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;

    private String eventType;

    @TableField(value = "from_version", updateStrategy = FieldStrategy.ALWAYS)
    private String fromVersion;

    private String toVersion;

    private String status;

    @TableField(value = "note", updateStrategy = FieldStrategy.ALWAYS)
    private String note;

    @TableField(value = "operator", updateStrategy = FieldStrategy.ALWAYS)
    private String operator;

    private Instant createTime;
}
