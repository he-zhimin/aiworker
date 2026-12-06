package com.aiworker.sop.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import com.aiworker.exception.aiworkerException;
import com.aiworker.sop.dto.SopGraph;
import com.aiworker.sop.dto.SopValidationResult;
import com.aiworker.sop.model.SopEntity;
import com.aiworker.sop.model.SopRevisionEntity;
import com.aiworker.sop.repository.SopMapper;
import com.aiworker.sop.repository.SopRevisionMapper;
import com.aiworker.workspace.core.config.WorkspaceDefaults;

import java.util.List;

/**
 * CRUD and lifecycle for SOP definitions.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SopService {

    public static final String STATUS_DRAFT = "draft";
    public static final String STATUS_PUBLISHED = "published";
    public static final String STATUS_ARCHIVED = "archived";

    private final SopMapper sopMapper;
    private final SopRevisionMapper revisionMapper;
    private final SopGraphValidator validator;
    private final ObjectMapper objectMapper;

    public List<SopEntity> list(Long workspaceId, String status, Long agentId) {
        LambdaQueryWrapper<SopEntity> wrapper = new LambdaQueryWrapper<SopEntity>()
                .eq(SopEntity::getWorkspaceId, normalizeWorkspace(workspaceId))
                .orderByDesc(SopEntity::getUpdateTime);
        if (status != null && !status.isBlank()) {
            wrapper.eq(SopEntity::getStatus, status);
        }
        if (agentId != null) {
            wrapper.and(w -> w.isNull(SopEntity::getAgentId).or().eq(SopEntity::getAgentId, agentId));
        }
        return sopMapper.selectList(wrapper);
    }

    public List<SopEntity> listPublishedForAgent(Long workspaceId, Long agentId) {
        LambdaQueryWrapper<SopEntity> wrapper = new LambdaQueryWrapper<SopEntity>()
                .eq(SopEntity::getWorkspaceId, normalizeWorkspace(workspaceId))
                .eq(SopEntity::getStatus, STATUS_PUBLISHED)
                .and(w -> w.isNull(SopEntity::getAgentId).or().eq(SopEntity::getAgentId, agentId))
                .orderByDesc(SopEntity::getUpdateTime);
        return sopMapper.selectList(wrapper);
    }

    public SopEntity get(Long id) {
        if (id == null) {
            return null;
        }
        return sopMapper.selectById(id);
    }

    public SopEntity require(Long id, Long workspaceId) {
        SopEntity sop = get(id);
        if (sop == null) {
            throw new aiworkerException(404, "SOP not found");
        }
        long wsId = normalizeWorkspace(workspaceId);
        if (sop.getWorkspaceId() != null && !sop.getWorkspaceId().equals(wsId)) {
            throw new aiworkerException("err.common.wrong_workspace", 403, "资源不属于当前工作区");
        }
        return sop;
    }

    public SopGraph parseGraph(SopEntity sop) {
        if (sop == null || sop.getGraphJson() == null || sop.getGraphJson().isBlank()) {
            return new SopGraph();
        }
        try {
            return objectMapper.readValue(sop.getGraphJson(), SopGraph.class);
        } catch (Exception e) {
            throw new aiworkerException(500, "SOP 图 JSON 解析失败: " + e.getMessage());
        }
    }

    public List<String> parseTriggers(SopEntity sop) {
        if (sop == null || sop.getTriggerIntentsJson() == null || sop.getTriggerIntentsJson().isBlank()) {
            return List.of();
        }
        try {
            return objectMapper.readValue(sop.getTriggerIntentsJson(), new TypeReference<List<String>>() {
            });
        } catch (Exception e) {
            return List.of();
        }
    }

    @Transactional
    public SopEntity create(Long workspaceId, Long agentId, String name, String description,
                            SopGraph graph, List<String> triggerIntents, Long createdBy) {
        SopGraph effective = graph == null ? new SopGraph() : graph;
        SopValidationResult validation = validator.validate(effective);
        if (!validation.valid()) {
            throw new aiworkerException(400, "SOP 校验失败: " + String.join("; ", validation.errors()));
        }
        SopEntity entity = new SopEntity();
        entity.setWorkspaceId(normalizeWorkspace(workspaceId));
        entity.setAgentId(agentId);
        entity.setName(requireName(firstNonBlank(name, effective.getName())));
        entity.setDescription(firstNonBlank(description, effective.getDescription()));
        entity.setVersion("1.0.0");
        entity.setStatus(STATUS_DRAFT);
        entity.setGraphJson(writeJson(effective));
        List<String> effectiveTriggers = triggerIntents != null && !triggerIntents.isEmpty()
                ? triggerIntents
                : (effective.getTriggerIntents() == null ? List.of() : effective.getTriggerIntents());
        entity.setTriggerIntentsJson(writeJson(effectiveTriggers));
        entity.setCreatedBy(createdBy);
        try {
            sopMapper.insert(entity);
        } catch (DuplicateKeyException e) {
            throw new aiworkerException(409, "同一工作区已存在同名 SOP: " + entity.getName());
        }
        snapshot(entity, "create");
        return entity;
    }

    @Transactional
    public SopEntity createDraft(Long workspaceId, Long agentId, String name, String description,
                                 SopGraph graph, List<String> triggerIntents, Long createdBy) {
        return create(workspaceId, agentId, name, description, graph, triggerIntents, createdBy);
    }

    @Transactional
    public SopEntity update(Long id, Long workspaceId, String name, String description,
                            SopGraph graph, List<String> triggerIntents) {
        SopEntity existing = require(id, workspaceId);
        if (STATUS_PUBLISHED.equals(existing.getStatus())) {
            // Editing a live SOP forks a new draft version instead of silently
            // changing behaviour for running conversations.
            existing.setVersion(nextPatch(existing.getVersion()));
            existing.setStatus(STATUS_DRAFT);
        }
        if (graph != null) {
            SopValidationResult validation = validator.validate(graph);
            if (!validation.valid()) {
                throw new aiworkerException(400, "SOP 校验失败: " + String.join("; ", validation.errors()));
            }
            existing.setGraphJson(writeJson(graph));
        }
        if (name != null && !name.isBlank()) {
            existing.setName(name.trim());
        } else if (graph != null && graph.getName() != null && !graph.getName().isBlank()) {
            existing.setName(graph.getName().trim());
        }
        if (description != null) {
            existing.setDescription(description);
        } else if (graph != null && graph.getDescription() != null) {
            existing.setDescription(graph.getDescription());
        }
        if (triggerIntents != null) {
            existing.setTriggerIntentsJson(writeJson(triggerIntents));
        } else if (graph != null && graph.getTriggerIntents() != null
                && !graph.getTriggerIntents().isEmpty()) {
            existing.setTriggerIntentsJson(writeJson(graph.getTriggerIntents()));
        }
        try {
            sopMapper.updateById(existing);
        } catch (DuplicateKeyException e) {
            throw new aiworkerException(409, "同一工作区已存在同名 SOP: " + existing.getName());
        }
        snapshot(existing, "update");
        return existing;
    }

    @Transactional
    public SopEntity publish(Long id, Long workspaceId) {
        SopEntity existing = require(id, workspaceId);
        SopValidationResult validation = validator.validate(parseGraph(existing));
        if (!validation.valid()) {
            throw new aiworkerException(400, "SOP 校验失败: " + String.join("; ", validation.errors()));
        }
        existing.setStatus(STATUS_PUBLISHED);
        sopMapper.updateById(existing);
        snapshot(existing, "publish");
        return existing;
    }

    @Transactional
    public SopEntity archive(Long id, Long workspaceId) {
        SopEntity existing = require(id, workspaceId);
        existing.setStatus(STATUS_ARCHIVED);
        sopMapper.updateById(existing);
        return existing;
    }

    @Transactional
    public void delete(Long id, Long workspaceId) {
        require(id, workspaceId);
        sopMapper.deleteById(id);
    }

    /**
     * Clone an existing SOP into a new draft. This is the primary "don't
     * rewrite it" path: copy a published flow, rename it, tweak a few nodes.
     */
    @Transactional
    public SopEntity duplicate(Long id, Long workspaceId, String newName, Long createdBy) {
        SopEntity source = require(id, workspaceId);
        SopEntity copy = new SopEntity();
        copy.setWorkspaceId(source.getWorkspaceId());
        copy.setAgentId(source.getAgentId());
        String baseName = (newName == null || newName.isBlank())
                ? source.getName() + " (副本)" : newName.trim();
        copy.setName(uniqueName(source.getWorkspaceId(), baseName));
        copy.setDescription(source.getDescription());
        copy.setVersion("1.0.0");
        copy.setStatus(STATUS_DRAFT);
        copy.setGraphJson(source.getGraphJson());
        copy.setTriggerIntentsJson(source.getTriggerIntentsJson());
        copy.setCreatedBy(createdBy);
        try {
            sopMapper.insert(copy);
        } catch (DuplicateKeyException e) {
            throw new aiworkerException(409, "同一工作区已存在同名 SOP: " + copy.getName());
        }
        snapshot(copy, "duplicate from " + source.getId());
        return copy;
    }

    /**
     * Apply a promoted agent branch back to the shared master SOP. Keeps the
     * master published and writes a revision snapshot with the promotion note.
     */
    @Transactional
    public SopEntity updateFromBranch(Long id, Long workspaceId, String name, String description,
                                      SopGraph graph, List<String> triggerIntents,
                                      String version, String note) {
        SopEntity master = require(id, workspaceId);
        SopValidationResult validation = validator.validate(graph);
        if (!validation.valid()) {
            throw new aiworkerException(400, "SOP 校验失败: " + String.join("; ", validation.errors()));
        }
        master.setName(requireName(name));
        master.setDescription(description);
        master.setGraphJson(writeJson(graph));
        master.setTriggerIntentsJson(writeJson(triggerIntents == null ? List.of() : triggerIntents));
        if (version != null && !version.isBlank()) {
            master.setVersion(version);
        }
        master.setStatus(STATUS_PUBLISHED);
        sopMapper.updateById(master);
        snapshot(master, note);
        return master;
    }

    public List<SopRevisionEntity> listRevisions(Long id, Long workspaceId) {
        require(id, workspaceId);
        return revisionMapper.selectList(new LambdaQueryWrapper<SopRevisionEntity>()
                .eq(SopRevisionEntity::getSopId, id)
                .orderByDesc(SopRevisionEntity::getCreateTime));
    }

    /**
     * Restore a snapshot. The restored SOP becomes a draft so a human must
     * publish it explicitly — rolling back should never make a flow live by
     * accident.
     */
    @Transactional
    public SopEntity rollback(Long id, String version, Long workspaceId) {
        SopEntity sop = require(id, workspaceId);
        SopRevisionEntity revision = revisionMapper.selectOne(
                new LambdaQueryWrapper<SopRevisionEntity>()
                        .eq(SopRevisionEntity::getSopId, id)
                        .eq(SopRevisionEntity::getVersion, version)
                        .last("LIMIT 1"));
        if (revision == null) {
            throw new aiworkerException(404, "SOP 版本不存在: " + version);
        }
        sop.setName(revision.getName());
        sop.setDescription(revision.getDescription());
        sop.setVersion(revision.getVersion());
        sop.setGraphJson(revision.getGraphJson());
        sop.setTriggerIntentsJson(revision.getTriggerIntentsJson());
        sop.setStatus(STATUS_DRAFT);
        sopMapper.updateById(sop);
        return sop;
    }

    void snapshot(SopEntity sop, String note) {
        if (sop == null || sop.getId() == null) {
            return;
        }
        SopRevisionEntity existing = revisionMapper.selectOne(
                new LambdaQueryWrapper<SopRevisionEntity>()
                        .eq(SopRevisionEntity::getSopId, sop.getId())
                        .eq(SopRevisionEntity::getVersion, sop.getVersion())
                        .last("LIMIT 1"));
        boolean fresh = existing == null;
        SopRevisionEntity row = fresh ? new SopRevisionEntity() : existing;
        if (fresh) {
            row.setSopId(sop.getId());
        }
        row.setWorkspaceId(sop.getWorkspaceId());
        row.setVersion(sop.getVersion());
        row.setName(sop.getName());
        row.setDescription(sop.getDescription());
        row.setStatus(sop.getStatus());
        row.setGraphJson(sop.getGraphJson());
        row.setTriggerIntentsJson(sop.getTriggerIntentsJson());
        row.setNote(note);
        row.setCreatedBy(sop.getCreatedBy());
        if (fresh) {
            revisionMapper.insert(row);
        } else {
            revisionMapper.updateById(row);
        }
    }

    private String uniqueName(Long workspaceId, String base) {
        String candidate = requireName(base);
        for (int i = 2; i <= 50; i++) {
            Long count = sopMapper.selectCount(new LambdaQueryWrapper<SopEntity>()
                    .eq(SopEntity::getWorkspaceId, workspaceId)
                    .eq(SopEntity::getName, candidate));
            if (count == null || count == 0) {
                return candidate;
            }
            candidate = base + " " + i;
        }
        return base + " " + System.currentTimeMillis();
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

    public SopValidationResult validate(SopGraph graph) {
        return validator.validate(graph);
    }

    public static long normalizeWorkspace(Long workspaceId) {
        return WorkspaceDefaults.orDefault(workspaceId);
    }

    private String requireName(String name) {
        if (name == null || name.isBlank()) {
            throw new aiworkerException(400, "SOP 名称不能为空");
        }
        String trimmed = name.trim();
        if (trimmed.length() > 128) {
            throw new aiworkerException(400, "SOP 名称过长");
        }
        return trimmed;
    }

    private String firstNonBlank(String first, String fallback) {
        if (first != null && !first.isBlank()) {
            return first;
        }
        return fallback == null ? "" : fallback;
    }

    private String writeJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (Exception e) {
            throw new aiworkerException(500, "JSON 序列化失败: " + e.getMessage());
        }
    }
}