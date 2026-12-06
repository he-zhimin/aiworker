package com.aiworker.sop.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import com.aiworker.exception.aiworkerException;
import com.aiworker.sop.dto.SopGraph;
import com.aiworker.sop.dto.SopValidationResult;
import com.aiworker.sop.model.SopBranchEntity;
import com.aiworker.sop.model.SopBranchVersionEntity;
import com.aiworker.sop.model.SopEntity;
import com.aiworker.sop.repository.SopBranchMapper;
import com.aiworker.sop.repository.SopBranchVersionMapper;
import com.aiworker.workspace.core.config.WorkspaceDefaults;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Per-agent SOP branches: a shared published master plus a private copy per
 * employee. Branches can be synced from master, promoted back, and rolled
 * back to their own version history.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SopBranchService {

    public static final String SYNCED = "synced";
    public static final String DIVERGED = "diverged";
    public static final String ACTIVE = "active";
    public static final String ARCHIVED = "archived";

    private final SopBranchMapper branchMapper;
    private final SopBranchVersionMapper versionMapper;
    private final SopService sopService;
    private final SopGraphValidator validator;
    private final ObjectMapper objectMapper;

    /** Effective SOP plus the branch that supplied its content (null = master). */
    public record EffectiveSop(SopEntity sop, Long branchId, SopBranchEntity branch) {
    }

    /** Published SOPs as the given agent would execute them. */
    public List<EffectiveSop> listEffectivePublished(Long workspaceId, Long agentId) {
        List<SopEntity> masters = sopService.listPublishedForAgent(workspaceId, agentId);
        if (agentId == null || masters.isEmpty()) {
            List<EffectiveSop> plain = new ArrayList<>();
            for (SopEntity master : masters) {
                plain.add(new EffectiveSop(master, null, null));
            }
            return plain;
        }
        List<Long> sopIds = masters.stream().map(SopEntity::getId).toList();
        Map<Long, SopBranchEntity> branches = new LinkedHashMap<>();
        for (SopBranchEntity branch : branchMapper.selectList(new LambdaQueryWrapper<SopBranchEntity>()
                .eq(SopBranchEntity::getAgentId, agentId)
                .eq(SopBranchEntity::getStatus, ACTIVE)
                .in(SopBranchEntity::getSopId, sopIds))) {
            branches.put(branch.getSopId(), branch);
        }
        List<EffectiveSop> result = new ArrayList<>();
        for (SopEntity master : masters) {
            SopBranchEntity branch = branches.get(master.getId());
            result.add(branch == null
                    ? new EffectiveSop(master, null, null)
                    : new EffectiveSop(project(master, branch), branch.getId(), branch));
        }
        return result;
    }

    /** Effective SOP for one master id, preferring the agent's branch. */
    public EffectiveSop effectiveForAgent(Long sopId, Long agentId) {
        SopEntity master = sopService.get(sopId);
        if (master == null) {
            return null;
        }
        if (agentId == null) {
            return new EffectiveSop(master, null, null);
        }
        SopBranchEntity branch = activeBranch(agentId, sopId);
        return branch == null
                ? new EffectiveSop(master, null, null)
                : new EffectiveSop(project(master, branch), branch.getId(), branch);
    }

    /** Projection used when resuming a conversation that pinned a branch. */
    public SopEntity projectForState(Long sopId, Long branchId) {
        SopEntity master = sopService.get(sopId);
        if (master == null) {
            return null;
        }
        if (branchId == null) {
            return master;
        }
        SopBranchEntity branch = branchMapper.selectById(branchId);
        return branch == null ? master : project(master, branch);
    }

    public Long resolveBranchId(Long agentId, Long sopId) {
        if (agentId == null) {
            return null;
        }
        SopBranchEntity branch = activeBranch(agentId, sopId);
        return branch == null ? null : branch.getId();
    }

    public List<SopBranchEntity> listBranches(Long sopId, Long workspaceId) {
        sopService.require(sopId, workspaceId);
        return branchMapper.selectList(new LambdaQueryWrapper<SopBranchEntity>()
                .eq(SopBranchEntity::getSopId, sopId)
                .orderByDesc(SopBranchEntity::getUpdateTime));
    }

    public SopBranchEntity getBranch(Long branchId, Long workspaceId) {
        SopBranchEntity branch = branchMapper.selectById(branchId);
        if (branch == null) {
            throw new aiworkerException(404, "SOP 分支不存在");
        }
        long ws = WorkspaceDefaults.orDefault(workspaceId);
        if (branch.getWorkspaceId() != null && !branch.getWorkspaceId().equals(ws)) {
            throw new aiworkerException("err.common.wrong_workspace", 403, "资源不属于当前工作区");
        }
        return branch;
    }

    @Transactional
    public SopBranchEntity ensureBranch(Long sopId, Long agentId, Long workspaceId, Long createdBy) {
        if (agentId == null) {
            throw new aiworkerException(400, "创建分支必须指定 agentId");
        }
        SopEntity master = sopService.require(sopId, workspaceId);
        if (!SopService.STATUS_PUBLISHED.equals(master.getStatus())) {
            throw new aiworkerException(400, "只有已发布的 SOP 可以创建员工分支");
        }
        SopBranchEntity existing = activeBranch(agentId, sopId);
        if (existing != null) {
            return existing;
        }
        SopBranchEntity branch = new SopBranchEntity();
        branch.setWorkspaceId(master.getWorkspaceId());
        branch.setAgentId(agentId);
        branch.setSopId(sopId);
        branch.setBaseVersion(master.getVersion());
        branch.setHeadVersion(master.getVersion());
        branch.setName(master.getName());
        branch.setDescription(master.getDescription());
        branch.setGraphJson(master.getGraphJson());
        branch.setTriggerIntentsJson(master.getTriggerIntentsJson());
        branch.setSyncState(SYNCED);
        branch.setStatus(ACTIVE);
        branch.setCreatedBy(createdBy);
        branchMapper.insert(branch);
        snapshot(branch, "branch created from master v" + master.getVersion());
        return branch;
    }

    @Transactional
    public SopBranchEntity updateBranch(Long branchId, Long workspaceId, String name, String description,
                                        SopGraph graph, List<String> triggerIntents, String note) {
        SopBranchEntity branch = getBranch(branchId, workspaceId);
        if (!ACTIVE.equals(branch.getStatus())) {
            throw new aiworkerException(400, "分支已归档，不能编辑");
        }
        if (graph != null) {
            SopValidationResult validation = validator.validate(graph);
            if (!validation.valid()) {
                throw new aiworkerException(400, "SOP 校验失败: " + String.join("; ", validation.errors()));
            }
            branch.setGraphJson(writeJson(graph));
        }
        if (name != null && !name.isBlank()) {
            branch.setName(name.trim());
        }
        if (description != null) {
            branch.setDescription(description);
        }
        if (triggerIntents != null) {
            branch.setTriggerIntentsJson(writeJson(triggerIntents));
        }
        branch.setHeadVersion(nextPatch(branch.getHeadVersion()));
        branch.setSyncState(DIVERGED);
        branchMapper.updateById(branch);
        snapshot(branch, note == null ? "branch update" : note);
        return branch;
    }

    @Transactional
    public SopBranchEntity syncBranch(Long branchId, Long workspaceId) {
        SopBranchEntity branch = getBranch(branchId, workspaceId);
        SopEntity master = sopService.require(branch.getSopId(), branch.getWorkspaceId());
        branch.setName(master.getName());
        branch.setDescription(master.getDescription());
        branch.setGraphJson(master.getGraphJson());
        branch.setTriggerIntentsJson(master.getTriggerIntentsJson());
        branch.setBaseVersion(master.getVersion());
        branch.setHeadVersion(nextPatch(master.getVersion()));
        branch.setSyncState(SYNCED);
        branchMapper.updateById(branch);
        snapshot(branch, "synced from master v" + master.getVersion());
        return branch;
    }

    @Transactional
    public SopEntity promoteBranch(Long branchId, Long workspaceId, Long createdBy) {
        SopBranchEntity branch = getBranch(branchId, workspaceId);
        SopEntity master = sopService.require(branch.getSopId(), branch.getWorkspaceId());
        SopGraph graph = parseGraph(branch.getGraphJson());
        List<String> triggers = parseTriggers(branch.getTriggerIntentsJson());
        String version = compareVersions(branch.getHeadVersion(), master.getVersion()) > 0
                ? branch.getHeadVersion() : nextPatch(master.getVersion());
        SopEntity promoted = sopService.updateFromBranch(master.getId(), master.getWorkspaceId(),
                branch.getName(), branch.getDescription(), graph, triggers, version,
                "promote branch " + branch.getId() + " agent=" + branch.getAgentId());
        branch.setBaseVersion(promoted.getVersion());
        branch.setHeadVersion(promoted.getVersion());
        branch.setSyncState(SYNCED);
        branchMapper.updateById(branch);
        snapshot(branch, "promoted to master v" + promoted.getVersion());
        return promoted;
    }

    public List<SopBranchVersionEntity> listVersions(Long branchId, Long workspaceId) {
        getBranch(branchId, workspaceId);
        return versionMapper.selectList(new LambdaQueryWrapper<SopBranchVersionEntity>()
                .eq(SopBranchVersionEntity::getBranchId, branchId)
                .orderByDesc(SopBranchVersionEntity::getCreateTime));
    }

    @Transactional
    public SopBranchEntity rollbackBranch(Long branchId, String version, Long workspaceId) {
        SopBranchEntity branch = getBranch(branchId, workspaceId);
        SopBranchVersionEntity snapshot = versionMapper.selectOne(
                new LambdaQueryWrapper<SopBranchVersionEntity>()
                        .eq(SopBranchVersionEntity::getBranchId, branchId)
                        .eq(SopBranchVersionEntity::getVersion, version)
                        .last("LIMIT 1"));
        if (snapshot == null) {
            throw new aiworkerException(404, "分支版本不存在: " + version);
        }
        branch.setName(snapshot.getName());
        branch.setDescription(snapshot.getDescription());
        branch.setGraphJson(snapshot.getGraphJson());
        branch.setTriggerIntentsJson(snapshot.getTriggerIntentsJson());
        branch.setHeadVersion(snapshot.getVersion());
        branch.setSyncState(DIVERGED);
        branchMapper.updateById(branch);
        return branch;
    }

    public SopGraph parseGraph(String json) {
        if (json == null || json.isBlank()) {
            return new SopGraph();
        }
        try {
            return objectMapper.readValue(json, SopGraph.class);
        } catch (Exception e) {
            throw new aiworkerException(500, "分支 SOP 图解析失败: " + e.getMessage());
        }
    }

    private SopBranchEntity activeBranch(Long agentId, Long sopId) {
        return branchMapper.selectOne(new LambdaQueryWrapper<SopBranchEntity>()
                .eq(SopBranchEntity::getAgentId, agentId)
                .eq(SopBranchEntity::getSopId, sopId)
                .eq(SopBranchEntity::getStatus, ACTIVE)
                .last("LIMIT 1"));
    }

    private SopEntity project(SopEntity master, SopBranchEntity branch) {
        SopEntity projected = new SopEntity();
        projected.setId(master.getId());
        projected.setWorkspaceId(master.getWorkspaceId());
        projected.setAgentId(master.getAgentId());
        projected.setName(branch.getName());
        projected.setDescription(branch.getDescription());
        projected.setVersion(branch.getHeadVersion());
        projected.setStatus(master.getStatus());
        projected.setGraphJson(branch.getGraphJson());
        projected.setTriggerIntentsJson(branch.getTriggerIntentsJson());
        projected.setCreatedBy(master.getCreatedBy());
        projected.setCreateTime(master.getCreateTime());
        projected.setUpdateTime(branch.getUpdateTime());
        return projected;
    }

    private void snapshot(SopBranchEntity branch, String note) {
        SopBranchVersionEntity existing = versionMapper.selectOne(
                new LambdaQueryWrapper<SopBranchVersionEntity>()
                        .eq(SopBranchVersionEntity::getBranchId, branch.getId())
                        .eq(SopBranchVersionEntity::getVersion, branch.getHeadVersion())
                        .last("LIMIT 1"));
        boolean fresh = existing == null;
        SopBranchVersionEntity row = fresh ? new SopBranchVersionEntity() : existing;
        if (fresh) {
            row.setBranchId(branch.getId());
        }
        row.setWorkspaceId(branch.getWorkspaceId());
        row.setAgentId(branch.getAgentId());
        row.setSopId(branch.getSopId());
        row.setVersion(branch.getHeadVersion());
        row.setName(branch.getName());
        row.setDescription(branch.getDescription());
        row.setGraphJson(branch.getGraphJson());
        row.setTriggerIntentsJson(branch.getTriggerIntentsJson());
        row.setNote(note);
        row.setCreatedBy(branch.getCreatedBy());
        if (fresh) {
            versionMapper.insert(row);
        } else {
            versionMapper.updateById(row);
        }
    }

    private List<String> parseTriggers(String json) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        try {
            return objectMapper.readValue(json, new TypeReference<List<String>>() {
            });
        } catch (Exception e) {
            return List.of();
        }
    }

    private String nextPatch(String version) {
        if (version == null || version.isBlank()) {
            return "1.0.0";
        }
        int dot = version.lastIndexOf('.');
        if (dot < 0) {
            return version + ".1";
        }
        try {
            int patch = Integer.parseInt(version.substring(dot + 1));
            return version.substring(0, dot + 1) + (patch + 1);
        } catch (NumberFormatException e) {
            return version + ".1";
        }
    }

    private int compareVersions(String left, String right) {
        String[] a = (left == null ? "0" : left).split("\\.");
        String[] b = (right == null ? "0" : right).split("\\.");
        int len = Math.max(a.length, b.length);
        for (int i = 0; i < len; i++) {
            int av = i < a.length ? parseInt(a[i]) : 0;
            int bv = i < b.length ? parseInt(b[i]) : 0;
            if (av != bv) {
                return Integer.compare(av, bv);
            }
        }
        return 0;
    }

    private int parseInt(String value) {
        try {
            return Integer.parseInt(value.replaceAll("[^0-9]", ""));
        } catch (Exception e) {
            return 0;
        }
    }

    private String writeJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (Exception e) {
            throw new aiworkerException(500, "JSON 序列化失败: " + e.getMessage());
        }
    }
}