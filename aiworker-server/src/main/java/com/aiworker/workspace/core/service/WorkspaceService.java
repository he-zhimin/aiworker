package com.aiworker.workspace.core.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import com.aiworker.exception.aiworkerException;
import com.aiworker.i18n.I18nService;
import com.aiworker.wiki.model.WikiKnowledgeBaseEntity;
import com.aiworker.wiki.service.WikiKnowledgeBaseService;
import com.aiworker.workspace.conversation.model.ConversationEntity;
import com.aiworker.workspace.conversation.repository.ConversationMapper;
import com.aiworker.workspace.core.model.WorkspaceAccessVO;
import com.aiworker.workspace.core.model.WorkspaceEntity;
import com.aiworker.workspace.core.model.WorkspaceMemberEntity;
import com.aiworker.workspace.core.model.WorkspaceWithRoleVO;
import com.aiworker.workspace.core.repository.WorkspaceMapper;
import com.aiworker.workspace.core.repository.WorkspaceMemberMapper;
import com.aiworker.workspace.core.security.RoleCapabilities;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 工作区业务服务
 *
 * @author aiworker Team
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class WorkspaceService {

    private final WorkspaceMapper workspaceMapper;
    private final WorkspaceMemberMapper memberMapper;
    private final ConversationMapper conversationMapper;
    private final WikiKnowledgeBaseService wikiKnowledgeBaseService;
    private final I18nService i18n;

    /** 默认工作区 slug */
    public static final String DEFAULT_SLUG = "default";

    /** 成员资格缓存：key = "workspaceId:userId"，value = role string（null 表示非成员） */
    private final Cache<String, String> membershipCache = Caffeine.newBuilder()
            .expireAfterWrite(Duration.ofSeconds(60))
            .maximumSize(1000)
            .build();

    // ==================== 工作区 CRUD ====================

    public List<WorkspaceEntity> listAll() {
        return workspaceMapper.selectList(
                new LambdaQueryWrapper<WorkspaceEntity>().orderByAsc(WorkspaceEntity::getCreateTime));
    }

    /**
     * 查询用户可见的工作区列表（用户是其成员的所有工作区）
     */
    public List<WorkspaceEntity> listByUserId(Long userId) {
        List<WorkspaceMemberEntity> memberships = memberMapper.selectList(
                new LambdaQueryWrapper<WorkspaceMemberEntity>()
                        .eq(WorkspaceMemberEntity::getUserId, userId));
        if (memberships.isEmpty()) {
            // 至少返回默认工作区
            WorkspaceEntity defaultWs = getBySlug(DEFAULT_SLUG);
            return defaultWs != null ? List.of(defaultWs) : List.of();
        }
        List<Long> wsIds = memberships.stream().map(WorkspaceMemberEntity::getWorkspaceId).toList();
        return workspaceMapper.selectBatchIds(wsIds);
    }

    /**
     * List workspaces visible to a user, each annotated with the user's membership
     * role. Global admins see every workspace (memberRole reflects their real
     * membership, or null when they are not actually a member).
     */
    public List<WorkspaceWithRoleVO> listWithRoleByUserId(Long userId, boolean isGlobalAdmin) {
        // Single-company internal deployment: workspace is a resource grouping,
        // not a human-membership boundary. Every authenticated account sees every
        // workspace; employee-level visibility is enforced by AgentAccessService.
        List<WorkspaceEntity> entities = listAll();
        String role = isGlobalAdmin ? "owner" : "member";
        List<WorkspaceWithRoleVO> result = new ArrayList<>(entities.size());
        for (WorkspaceEntity ws : entities) {
            result.add(WorkspaceWithRoleVO.from(ws, role, isGlobalAdmin));
        }
        return result;
    }

    /**
     * Resolve the user's access summary for a workspace. Used by
     * {@code GET /api/v1/workspaces/&#123;id&#125;/access} so the frontend can
     * refresh its capability set after a role change without reloading the page.
     */
    public WorkspaceAccessVO getAccess(Long workspaceId, Long userId, boolean isGlobalAdmin) {
        // Workspace membership is no longer a human permission boundary.
        // Global admin gets owner capabilities; every other account gets the
        // standard member set. Employee-level restrictions live in
        // AgentAccessService (agent_scope + aiworker_user_agent_access).
        String effective = isGlobalAdmin ? "owner" : "member";
        Set<String> capabilities = RoleCapabilities.forRole(effective);
        return new WorkspaceAccessVO(workspaceId, effective, isGlobalAdmin, effective, capabilities);
    }

    public WorkspaceEntity getById(Long id) {
        WorkspaceEntity entity = workspaceMapper.selectById(id);
        if (entity == null) {
            throw new aiworkerException("err.workspace.not_found", "工作区不存在: " + id);
        }
        return entity;
    }

    public WorkspaceEntity getBySlug(String slug) {
        return workspaceMapper.selectOne(
                new LambdaQueryWrapper<WorkspaceEntity>()
                        .eq(WorkspaceEntity::getSlug, slug));
    }

    /**
     * Derive a URL-safe, unique slug from a workspace name. Non-alphanumeric
     * runs collapse to a single hyphen; a name with no ASCII alphanumerics
     * (e.g. a purely Chinese name) falls back to a generic base. A numeric
     * suffix is appended until the slug is free.
     */
    private String generateUniqueSlug(String name) {
        String base = (name == null ? "" : name.toLowerCase())
                .replaceAll("[^a-z0-9]+", "-")
                .replaceAll("^-|-$", "");
        if (base.isBlank()) {
            base = "workspace";
        }
        String slug = base;
        int n = 1;
        while (getBySlug(slug) != null) {
            slug = base + "-" + (++n);
        }
        return slug;
    }

    @Transactional
    public WorkspaceEntity create(WorkspaceEntity entity, Long creatorUserId) {
        // Auto-derive a slug from the name when the caller did not supply one,
        // so workspace creation never fails on the NOT NULL slug column.
        if (entity.getSlug() == null || entity.getSlug().isBlank()) {
            entity.setSlug(generateUniqueSlug(entity.getName()));
        }
        // 验证 slug 唯一
        if (getBySlug(entity.getSlug()) != null) {
            throw new aiworkerException("err.workspace.slug_exists", "工作区标识已存在: " + entity.getSlug());
        }
        entity.setOwnerId(creatorUserId);
        workspaceMapper.insert(entity);

        // 创建者自动成为 owner
        WorkspaceMemberEntity member = new WorkspaceMemberEntity();
        member.setWorkspaceId(entity.getId());
        member.setUserId(creatorUserId);
        member.setRole("owner");
        memberMapper.insert(member);

        // Seed the per-workspace tasks conversation so cron output (now routed
        // there by CronConversationResolver) shows up in the sidebar from day
        // one. The V65 migration handles existing workspaces; this hook covers
        // workspaces created post-upgrade.
        seedTasksConversation(entity.getId());

        log.info("Created workspace: {} (slug={}, owner={})", entity.getName(), entity.getSlug(), creatorUserId);
        return entity;
    }

    private void seedTasksConversation(Long workspaceId) {
        if (workspaceId == null) return;
        ConversationEntity tasks = new ConversationEntity();
        tasks.setConversationId("tasks_" + workspaceId);
        tasks.setTitle(i18n != null ? i18n.msg("cron.tasks_conversation.title") : "📋 Scheduled Tasks");
        tasks.setUsername("system");
        tasks.setMessageCount(0);
        tasks.setLastActiveTime(java.time.LocalDateTime.now());
        tasks.setStreamStatus("idle");
        tasks.setWorkspaceId(workspaceId);
        try {
            conversationMapper.insert(tasks);
        } catch (Exception e) {
            // Non-fatal: workspace creation succeeds even if the seed fails;
            // the conversation will be lazy-created on the first cron save
            // since saveMessage upserts the conversation row.
            log.warn("[WorkspaceService] Failed to seed tasks conversation for workspace {}: {}",
                    workspaceId, e.getMessage());
        }
    }

    public WorkspaceEntity update(WorkspaceEntity entity) {
        WorkspaceEntity existing = getById(entity.getId());
        // slug 为 null 时保留原值，不做修改
        if (entity.getSlug() == null) {
            entity.setSlug(existing.getSlug());
        }
        // 不允许修改默认工作区的 slug
        if (DEFAULT_SLUG.equals(existing.getSlug()) && !DEFAULT_SLUG.equals(entity.getSlug())) {
            throw new aiworkerException("err.workspace.cannot_modify_default", "不能修改默认工作区的标识");
        }
        // 验证 slug 唯一性（如果修改了 slug）
        if (!entity.getSlug().equals(existing.getSlug())) {
            if (getBySlug(entity.getSlug()) != null) {
                throw new aiworkerException("err.workspace.slug_exists", "工作区标识已存在: " + entity.getSlug());
            }
        }
        workspaceMapper.updateById(entity);
        return entity;
    }

    @Transactional
    public void delete(Long id) {
        WorkspaceEntity existing = getById(id);
        if (DEFAULT_SLUG.equals(existing.getSlug())) {
            throw new aiworkerException("err.workspace.cannot_delete_default", "不能删除默认工作区");
        }
        // Cascade delete first: knowledge bases own the only workspace-scoped
        // child rows (pages/chunks/raw materials/citations/jobs). Deleting the
        // workspace row on its own would orphan all of that data, which is why
        // deletion used to fail while KBs were present. Deleting the KB through
        // its service also cascades the children in the same transaction.
        List<WikiKnowledgeBaseEntity> kbs = wikiKnowledgeBaseService.listByWorkspace(id);
        for (WikiKnowledgeBaseEntity kb : kbs) {
            wikiKnowledgeBaseService.delete(kb.getId());
        }
        // Drop member associations so no membership rows outlive the workspace.
        memberMapper.delete(new LambdaQueryWrapper<WorkspaceMemberEntity>()
                .eq(WorkspaceMemberEntity::getWorkspaceId, id));
        workspaceMapper.deleteById(id);
        log.info("Deleted workspace: {} (id={}, knowledgeBases={})",
                existing.getName(), id, kbs.size());
    }

    // ==================== 成员管理 ====================

    public List<WorkspaceMemberEntity> listMembers(Long workspaceId) {
        return memberMapper.selectList(
                new LambdaQueryWrapper<WorkspaceMemberEntity>()
                        .eq(WorkspaceMemberEntity::getWorkspaceId, workspaceId)
                        .orderByAsc(WorkspaceMemberEntity::getCreateTime));
    }

    public WorkspaceMemberEntity getMembership(Long workspaceId, Long userId) {
        return memberMapper.selectOne(
                new LambdaQueryWrapper<WorkspaceMemberEntity>()
                        .eq(WorkspaceMemberEntity::getWorkspaceId, workspaceId)
                        .eq(WorkspaceMemberEntity::getUserId, userId));
    }

    @Transactional
    public WorkspaceMemberEntity addMember(Long workspaceId, Long userId, String role) {
        // 验证工作区存在
        getById(workspaceId);
        // 检查是否已是成员
        WorkspaceMemberEntity existing = getMembership(workspaceId, userId);
        if (existing != null) {
            throw new aiworkerException("err.workspace.member_exists", 409, "用户已经是该工作区的成员");
        }
        WorkspaceMemberEntity member = new WorkspaceMemberEntity();
        member.setWorkspaceId(workspaceId);
        member.setUserId(userId);
        member.setRole(normalizeAssignableRole(role));
        memberMapper.insert(member);
        evictMembershipCache(workspaceId, userId);
        log.info("Added member to workspace: userId={}, workspaceId={}, role={}", userId, workspaceId, member.getRole());
        return member;
    }

    public WorkspaceMemberEntity updateMemberRole(Long workspaceId, Long userId, String role) {
        WorkspaceMemberEntity member = getMembership(workspaceId, userId);
        if (member == null) {
            throw new aiworkerException("err.workspace.not_member", 404, "用户不是该工作区的成员");
        }
        if ("owner".equals(member.getRole())) {
            throw new aiworkerException("err.workspace.cannot_modify_owner", 400, "不能修改工作区拥有者的角色");
        }
        member.setRole(normalizeAssignableRole(role));
        memberMapper.updateById(member);
        evictMembershipCache(workspaceId, userId);
        return member;
    }

    private String normalizeAssignableRole(String role) {
        String normalized = role == null || role.isBlank() ? "member" : role.trim();
        return switch (normalized) {
            case "admin", "member", "viewer" -> normalized;
            case "owner" -> throw new aiworkerException(
                    "err.workspace.invalid_member_role", 400, "不能通过成员管理授予 owner 角色");
            default -> throw new aiworkerException(
                    "err.workspace.invalid_member_role", 400, "无效的成员角色: " + normalized);
        };
    }

    public void removeMember(Long workspaceId, Long userId) {
        WorkspaceMemberEntity member = getMembership(workspaceId, userId);
        if (member == null) {
            throw new aiworkerException("err.workspace.not_member", 404, "用户不是该工作区的成员");
        }
        if ("owner".equals(member.getRole())) {
            throw new aiworkerException("err.workspace.cannot_remove_owner", 400, "不能移除工作区拥有者");
        }
        memberMapper.deleteById(member.getId());
        evictMembershipCache(workspaceId, userId);
        log.info("Removed member from workspace: userId={}, workspaceId={}", userId, workspaceId);
    }

    // ==================== 权限检查 ====================

    /**
     * 检查用户是否有指定工作区的最低角色权限
     *
     * @param workspaceId 工作区 ID
     * @param userId      用户 ID
     * @param minRole     最低角色要求：owner > admin > member > viewer
     * @return true 如果用户有足够权限
     */
    public boolean hasPermission(Long workspaceId, Long userId, String minRole) {
        WorkspaceMemberEntity member = getMembership(workspaceId, userId);
        if (member == null) {
            return false;
        }
        return roleLevel(member.getRole()) >= roleLevel(minRole);
    }

    /**
     * 断言用户有指定权限，否则抛异常
     */
    public void requirePermission(Long workspaceId, Long userId, String minRole) {
        if (!hasPermission(workspaceId, userId, minRole)) {
            throw new aiworkerException("err.workspace.insufficient_permission", 403, "权限不足：需要 " + minRole + " 或更高角色");
        }
    }

    /**
     * 带缓存的权限检查（拦截器高频调用，避免每次请求查库）
     */
    public boolean hasPermissionCached(Long workspaceId, Long userId, String minRole) {
        String cacheKey = workspaceId + ":" + userId;
        String role = membershipCache.get(cacheKey, k -> {
            WorkspaceMemberEntity member = getMembership(workspaceId, userId);
            return member != null ? member.getRole() : "";
        });
        if (role == null || role.isEmpty()) {
            return false;
        }
        return roleLevel(role) >= roleLevel(minRole);
    }

    /**
     * 清除指定 workspace + user 的成员资格缓存（成员变更时调用）
     */
    public void evictMembershipCache(Long workspaceId, Long userId) {
        membershipCache.invalidate(workspaceId + ":" + userId);
    }

    private int roleLevel(String role) {
        return switch (role) {
            case "owner" -> 4;
            case "admin" -> 3;
            case "member" -> 2;
            case "viewer" -> 1;
            default -> 0;
        };
    }
}
