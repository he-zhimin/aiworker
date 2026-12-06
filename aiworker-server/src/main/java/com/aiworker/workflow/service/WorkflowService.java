package com.aiworker.workflow.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import com.aiworker.exception.aiworkerException;
import com.aiworker.workflow.compiler.PublishContext;
import com.aiworker.workflow.compiler.WorkflowAclPort;
import com.aiworker.workflow.compiler.WorkflowCompiler;
import com.aiworker.workflow.model.WorkflowEntity;
import com.aiworker.workflow.model.WorkflowRevisionEntity;
import com.aiworker.workflow.repository.WorkflowMapper;
import com.aiworker.workflow.repository.WorkflowRevisionMapper;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;

/**
 * Workflow CRUD + draft / publish lifecycle. Drafts live inline on the
 * {@code aiworker_workflow} row; publishing compiles the draft and writes a
 * fresh row into {@code aiworker_workflow_revision} with a monotonically
 * increasing per-workflow revision number, then atomically points
 * {@code latest_revision_id} at it.
 */
@Service
@RequiredArgsConstructor
public class WorkflowService {

    private final WorkflowMapper workflowMapper;
    private final WorkflowRevisionMapper revisionMapper;
    private final WorkflowCompiler compiler;
    private final WorkflowAclPort aclPort;

    public List<WorkflowEntity> listByWorkspace(long workspaceId) {
        List<WorkflowEntity> rows = workflowMapper.selectList(new LambdaQueryWrapper<WorkflowEntity>()
                .eq(WorkflowEntity::getWorkspaceId, workspaceId)
                .orderByDesc(WorkflowEntity::getUpdateTime));
        attachRevisionNumbers(rows);
        return rows;
    }

    /**
     * Batch-populate {@link WorkflowEntity#getLatestRevisionNumber()} so the
     * workflow list shows a human version ("v3") instead of the latestRevisionId
     * snowflake. One query for the whole page; no-op when nothing is published.
     */
    private void attachRevisionNumbers(List<WorkflowEntity> workflows) {
        List<Long> ids = workflows.stream()
                .map(WorkflowEntity::getLatestRevisionId)
                .filter(Objects::nonNull)
                .distinct()
                .toList();
        if (ids.isEmpty()) {
            return;
        }
        Map<Long, Integer> numberById = revisionMapper.selectBatchIds(ids).stream()
                .collect(Collectors.toMap(WorkflowRevisionEntity::getId, WorkflowRevisionEntity::getRevision));
        for (WorkflowEntity wf : workflows) {
            if (wf.getLatestRevisionId() != null) {
                wf.setLatestRevisionNumber(numberById.get(wf.getLatestRevisionId()));
            }
        }
    }

    /**
     * Workspace-scoped lookup. All read paths that take a raw {@code id}
     * must use this so callers can't fetch a row from another tenant just
     * by guessing a numeric id. Returns {@code null} when the row exists
     * but lives in a different workspace (treated as "not found" so the
     * caller doesn't get a side-channel signal that the id is real).
     */
    public WorkflowEntity get(long id, long workspaceId) {
        WorkflowEntity row = workflowMapper.selectById(id);
        if (row == null) return null;
        if (row.getWorkspaceId() == null || row.getWorkspaceId() != workspaceId) return null;
        return row;
    }

    /**
     * Populate {@link WorkflowEntity#getPublishedGraphJson()} from the latest
     * revision. The editor needs this because {@link #publish} clears the inline
     * draft on publish — without the published graph the canvas would render
     * empty for any published workflow. No-op when the workflow was never
     * published or the revision row is missing.
     */
    public void attachPublishedGraph(WorkflowEntity workflow) {
        if (workflow == null || workflow.getLatestRevisionId() == null) {
            return;
        }
        WorkflowRevisionEntity revision = revisionMapper.selectById(workflow.getLatestRevisionId());
        if (revision != null) {
            workflow.setPublishedGraphJson(revision.getGraphJson());
            workflow.setLatestRevisionNumber(revision.getRevision());
        }
    }

    /**
     * Same as {@link #get(long, long)} but throws when the row is missing.
     * Used by mutation paths that can fail loudly instead of returning null.
     */
    private WorkflowEntity getOrThrow(long id, long workspaceId) {
        WorkflowEntity row = get(id, workspaceId);
        if (row == null) {
            throw new IllegalArgumentException("workflow not found: " + id);
        }
        return row;
    }

    @Transactional
    public WorkflowEntity create(WorkflowEntity workflow) {
        if (workflow.getEnabled() == null) workflow.setEnabled(true);
        // Pre-check name uniqueness so the duplicate path surfaces as a friendly
        // 409 instead of an opaque 500 from the uk_workflow_workspace_name
        // unique index hitting the catch-all handler.
        requireUniqueName(workflow.getWorkspaceId(), workflow.getName(), null);
        workflowMapper.insert(workflow);
        return workflow;
    }

    /**
     * Update workflow metadata (name / description / enabled). The patch
     * shape is deliberately narrow: the caller cannot replace
     * {@code draftJson}, {@code latest_revision_id}, or {@code workspace_id}
     * through this path. Without that narrowing, a metadata-only save from
     * the UI would clobber the draft because the request body wouldn't
     * carry it.
     */
    @Transactional
    public WorkflowEntity updateMetadata(long id, long workspaceId, String name,
                                         String description, Boolean enabled) {
        WorkflowEntity existing = getOrThrow(id, workspaceId);
        if (name != null && !name.equals(existing.getName())) {
            requireUniqueName(workspaceId, name, id);
            existing.setName(name);
        }
        if (description != null) existing.setDescription(description);
        if (enabled != null) existing.setEnabled(enabled);
        // draftJson / latest_revision_id / workspace_id are intentionally
        // left untouched here — those move only through saveDraft / publish.
        workflowMapper.updateById(existing);
        return existing;
    }

    @Transactional
    public WorkflowEntity saveDraft(long id, long workspaceId, String draftJson, Long updatedBy) {
        WorkflowEntity row = getOrThrow(id, workspaceId);
        row.setDraftJson(draftJson);
        row.setDraftUpdatedAt(LocalDateTime.now());
        row.setDraftUpdatedBy(updatedBy);
        workflowMapper.updateById(row);
        return row;
    }

    @Transactional
    public void delete(long id, long workspaceId) {
        getOrThrow(id, workspaceId);
        workflowMapper.deleteById(id);
    }

    /**
     * Compile the workflow's current draft and persist it as a new revision
     * pointed at by {@code latest_revision_id}. Throws
     * {@link com.aiworker.workflow.compiler.WorkflowCompileFailedException} when
     * the compiler reports any errors.
     */
    @Transactional
    public PublishOutcome publish(long workflowId, long workspaceId, Long publisherId, String publishedNote) {
        WorkflowEntity workflow = lockForPublish(workflowId, workspaceId);
        String draft = workflow.getDraftJson();
        if (draft == null || draft.isBlank()) {
            throw new IllegalStateException("cannot publish workflow " + workflowId
                    + " without a draft");
        }
        PublishOutcome outcome = persistRevision(workflow, workspaceId, publisherId, draft, publishedNote);
        // RFC v0 contract: publishing clears the inline draft on the
        // workflow row. The published revision is now the canonical
        // graph; keeping the draft would let the UI show "draft + v3"
        // when in fact the draft has just become v3, which confuses
        // operators ("did my changes go in?"). Authors who want a
        // continuing-edit flow can re-save a fresh draft after publish;
        // it'll show up as "draft modified after publish" naturally.
        workflow.setDraftJson(null);
        workflow.setDraftSchemaVersion(null);
        workflow.setDraftUpdatedBy(null);
        workflow.setDraftUpdatedAt(null);
        workflowMapper.updateById(workflow);
        return outcome;
    }

    /**
     * Publish an explicit graph (used when a run-suggestion patches the
     * latest published revision instead of the inline draft). The draft is
     * left untouched: suggestion application never consumes unsaved work.
     */
    @Transactional
    public PublishOutcome publishGraph(long workflowId, long workspaceId, Long publisherId,
                                       String graphJson, String publishedNote) {
        if (graphJson == null || graphJson.isBlank()) {
            throw new IllegalStateException("cannot publish workflow " + workflowId
                    + " with an empty graph");
        }
        WorkflowEntity workflow = lockForPublish(workflowId, workspaceId);
        return persistRevision(workflow, workspaceId, publisherId, graphJson, publishedNote);
    }

    /**
     * Row-lock the workflow for the entire publish transaction so two
     * concurrent publishes serialize on the same monotonic next revision
     * — without this, both compute max+1 and the second one trips
     * uk_workflow_revision while leaving the latest_revision_id pointer
     * ambiguous. Cross-workspace attempts get the same surface as
     * "not found" so callers can't probe id existence by error message.
     */
    private WorkflowEntity lockForPublish(long workflowId, long workspaceId) {
        WorkflowEntity workflow = workflowMapper.selectByIdForUpdate(workflowId);
        if (workflow == null || workflow.getWorkspaceId() == null
                || workflow.getWorkspaceId() != workspaceId) {
            throw new IllegalArgumentException("workflow not found: " + workflowId);
        }
        return workflow;
    }

    private PublishOutcome persistRevision(WorkflowEntity workflow, long workspaceId,
                                           Long publisherId, String graphJson, String publishedNote) {
        // PublishContext is (workspaceId, publisherId) — mind the order.
        // ACL validators read ctx.workspaceId() to scope agent / channel /
        // employee resolution; passing the publisherId in that slot
        // would silently let cross-workspace references through.
        PublishContext ctx = new PublishContext(workspaceId,
                publisherId == null ? 0L : publisherId);
        WorkflowCompiler.Result compileResult = compiler.compile(graphJson, ctx, aclPort);
        compileResult.requireOk();

        int nextRevision = nextRevisionNumber(workflow.getId());
        WorkflowRevisionEntity revision = new WorkflowRevisionEntity();
        revision.setWorkflowId(workflow.getId());
        revision.setRevision(nextRevision);
        revision.setGraphJson(graphJson);
        revision.setSchemaVersion(compileResult.graph().schemaVersion() == null
                ? "1.0" : compileResult.graph().schemaVersion());
        revision.setPublishedNote(publishedNote);
        revision.setPublishedBy(publisherId);
        revisionMapper.insert(revision);

        workflow.setLatestRevisionId(revision.getId());
        workflowMapper.updateById(workflow);
        return new PublishOutcome(workflow, revision);
    }

    /**
     * Reject a create / rename whose name already exists in the workspace. The
     * underlying table carries a unique index on (workspace_id, name, deleted),
     * so without this pre-check the duplicate insert would bubble up as a
     * generic 500 with a database-level "duplicate entry" message. Pass a
     * non-null {@code excludeId} on rename so the row doesn't see itself as a
     * conflict.
     */
    private void requireUniqueName(Long workspaceId, String name, Long excludeId) {
        if (name == null || name.isBlank()) {
            throw new aiworkerException("err.workflow.name_required", 400,
                    "工作流名称不能为空");
        }
        if (workspaceId == null) {
            return;
        }
        LambdaQueryWrapper<WorkflowEntity> q = new LambdaQueryWrapper<WorkflowEntity>()
                .eq(WorkflowEntity::getWorkspaceId, workspaceId)
                .eq(WorkflowEntity::getName, name);
        if (excludeId != null) {
            q.ne(WorkflowEntity::getId, excludeId);
        }
        Long count = workflowMapper.selectCount(q);
        if (count != null && count > 0) {
            throw new aiworkerException("err.workflow.duplicate_name", 409,
                    "工作区内已存在同名工作流: " + name);
        }
    }

    private int nextRevisionNumber(long workflowId) {
        WorkflowRevisionEntity max = revisionMapper.selectOne(new LambdaQueryWrapper<WorkflowRevisionEntity>()
                .eq(WorkflowRevisionEntity::getWorkflowId, workflowId)
                .orderByDesc(WorkflowRevisionEntity::getRevision)
                .last("LIMIT 1"));
        return max == null ? 1 : max.getRevision() + 1;
    }

    /** Snapshot returned to controllers after a successful publish. */
    public record PublishOutcome(WorkflowEntity workflow, WorkflowRevisionEntity revision) {}
}
