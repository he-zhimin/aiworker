package com.aiworker.requirement;

import com.aiworker.auth.model.UserEntity;

/**
 * 调用者身份快照：{@code admin} 为全局管理员（可管理任意需求），
 * 否则只有需求 owner 可以执行写操作。
 */
public record RequirementActor(Long userId, boolean admin) {

    public static RequirementActor from(UserEntity user) {
        if (user == null) {
            return new RequirementActor(null, false);
        }
        return new RequirementActor(user.getId(), "admin".equalsIgnoreCase(user.getRole()));
    }
}
