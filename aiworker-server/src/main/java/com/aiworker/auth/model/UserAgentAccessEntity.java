package com.aiworker.auth.model;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 账号 → 员工可见范围映射。仅当 {@link UserEntity#getAgentScope()} 为
 * {@code assigned} 时生效；管理员与 {@code all} 账号不受此表限制。
 */
@Data
@TableName("aiworker_user_agent_access")
public class UserAgentAccessEntity {

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;

    private Long userId;

    private Long agentId;

    private LocalDateTime createTime;
}