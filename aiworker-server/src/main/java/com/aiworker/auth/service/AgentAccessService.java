package com.aiworker.auth.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import com.aiworker.auth.model.UserAgentAccessEntity;
import com.aiworker.auth.model.UserEntity;
import com.aiworker.auth.repository.UserAgentAccessMapper;
import com.aiworker.auth.repository.UserMapper;
import com.aiworker.exception.aiworkerException;

import java.time.LocalDateTime;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 账号 → 员工可见范围。
 *
 * <p>规则（单公司内部部署）：
 * <ul>
 *   <li>role = admin：永远可见全部员工；</li>
 *   <li>agent_scope = all（默认）：可见全部员工；</li>
 *   <li>agent_scope = assigned：仅可见 aiworker_user_agent_access 中的员工。</li>
 * </ul>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AgentAccessService {

    public static final String SCOPE_ALL = "all";
    public static final String SCOPE_ASSIGNED = "assigned";

    private final UserMapper userMapper;
    private final UserAgentAccessMapper accessMapper;
    private final AuthUserCache userCache;

    public boolean isAdmin(UserEntity user) {
        return user != null && "admin".equalsIgnoreCase(user.getRole());
    }

    public boolean canAccess(UserEntity user, Long agentId) {
        if (user == null) {
            return false;
        }
        if (isAdmin(user)) {
            return true;
        }
        // 只有显式 all 才放行；未知/拼错的 scope 按 assigned 处理（fail-closed）。
        if (isScopeAll(user)) {
            return true;
        }
        if (!SCOPE_ASSIGNED.equalsIgnoreCase(user.getAgentScope()) || agentId == null) {
            return false;
        }
        return accessMapper.selectCount(new LambdaQueryWrapper<UserAgentAccessEntity>()
                .eq(UserAgentAccessEntity::getUserId, user.getId())
                .eq(UserAgentAccessEntity::getAgentId, agentId)) > 0;
    }

    /** null 表示不限制（全部员工）；否则返回可见员工 ID 集合。 */
    public Set<Long> visibleAgentIds(UserEntity user) {
        if (user == null) {
            return Set.of();
        }
        if (isAdmin(user) || isScopeAll(user)) {
            return null;
        }
        // 未知 scope 不放行任何员工。
        if (!SCOPE_ASSIGNED.equalsIgnoreCase(user.getAgentScope())) {
            return Set.of();
        }
        return accessMapper.selectList(new LambdaQueryWrapper<UserAgentAccessEntity>()
                        .eq(UserAgentAccessEntity::getUserId, user.getId()))
                .stream()
                .map(UserAgentAccessEntity::getAgentId)
                .collect(Collectors.toCollection(LinkedHashSet::new));
    }

    private boolean isScopeAll(UserEntity user) {
        // 仅 null（历史未回填）与显式 all 视为不限；空串等异常值按未知处理。
        String scope = user.getAgentScope();
        return scope == null || SCOPE_ALL.equalsIgnoreCase(scope);
    }

    /** 删除某账号的全部员工可见范围映射。 */
public void clearAccess(Long userId) {
        accessMapper.delete(new LambdaQueryWrapper<UserAgentAccessEntity>()
                .eq(UserAgentAccessEntity::getUserId, userId));
    }

    public List<Long> assignedAgentIds(Long userId) {
        return accessMapper.selectList(new LambdaQueryWrapper<UserAgentAccessEntity>()
                        .eq(UserAgentAccessEntity::getUserId, userId))
                .stream()
                .map(UserAgentAccessEntity::getAgentId)
                .toList();
    }

    /**
     * 管理员设置某个账号的可见范围。assigned 时覆盖式写入 agentIds。
     */
    @Transactional
    public void replaceAccess(Long userId, String scope, List<Long> agentIds) {
        String normalized = SCOPE_ASSIGNED.equalsIgnoreCase(scope) ? SCOPE_ASSIGNED : SCOPE_ALL;
        UserEntity user = userMapper.selectById(userId);
        if (user == null) {
            throw new aiworkerException("err.auth.user_not_found", "用户不存在");
        }
        userMapper.update(null, new LambdaUpdateWrapper<UserEntity>()
                .eq(UserEntity::getId, userId)
                .set(UserEntity::getAgentScope, normalized));
        userCache.invalidate(user.getUsername());

        accessMapper.delete(new LambdaQueryWrapper<UserAgentAccessEntity>()
                .eq(UserAgentAccessEntity::getUserId, userId));

        if (!SCOPE_ASSIGNED.equals(normalized) || agentIds == null || agentIds.isEmpty()) {
            return;
        }
        Set<Long> unique = new LinkedHashSet<>(agentIds);
        for (Long agentId : unique) {
            if (agentId == null) {
                continue;
            }
            UserAgentAccessEntity row = new UserAgentAccessEntity();
            row.setUserId(userId);
            row.setAgentId(agentId);
            row.setCreateTime(LocalDateTime.now());
            accessMapper.insert(row);
        }
    }
}