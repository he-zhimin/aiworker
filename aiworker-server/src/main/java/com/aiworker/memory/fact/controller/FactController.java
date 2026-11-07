package com.aiworker.memory.fact.controller;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import com.aiworker.auth.service.AgentScopeGuard;
import com.aiworker.common.result.R;
import com.aiworker.memory.MemoryProperties;
import com.aiworker.memory.fact.model.FactContradictionEntity;
import com.aiworker.memory.fact.model.FactEntity;
import com.aiworker.memory.fact.projection.FactProjectionBuilder;
import com.aiworker.memory.fact.query.FactQueryService;
import com.aiworker.memory.fact.repository.FactContradictionMapper;
import com.aiworker.memory.fact.repository.FactMapper;
import com.aiworker.workspace.core.annotation.RequireWorkspaceRole;
import com.aiworker.workspace.document.WorkspaceFileService;
import com.aiworker.workspace.document.model.WorkspaceFileEntity;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

/**
 * Fact management API — forget, feedback, contradiction resolution.
 *
 * @author aiworker Team
 */
@Tag(name = "Facts")
@Slf4j
@RestController
@RequestMapping("/api/v1/memory/{agentId}/facts")
@RequiredArgsConstructor
public class FactController {

    private final FactMapper factMapper;
    private final FactContradictionMapper contradictionMapper;
    private final FactProjectionBuilder projectionBuilder;
    private final WorkspaceFileService workspaceFileService;
    private final MemoryProperties properties;
    private final AgentScopeGuard agentScopeGuard;

    @Operation(summary = "List facts for an agent")
    @GetMapping
    @RequireWorkspaceRole("member")
    public R<List<FactEntity>> listFacts(@PathVariable Long agentId,
                                          @RequestParam(required = false) String keyword) {
        agentScopeGuard.require(agentId);
        LambdaQueryWrapper<FactEntity> query = new LambdaQueryWrapper<FactEntity>()
                .eq(FactEntity::getAgentId, agentId)
                .eq(FactEntity::getDeleted, 0);
        if (keyword != null && !keyword.isBlank()) {
            query.and(w -> w.like(FactEntity::getSubject, keyword)
                    .or().like(FactEntity::getObjectValue, keyword));
        }
        query.orderByDesc(FactEntity::getTrust).last("LIMIT 50");
        return R.ok(factMapper.selectList(query));
    }

    @Operation(summary = "Forget a fact — writes canonical metadata, rebuilds projection")
    @PostMapping("/{factId}/forget")
    @RequireWorkspaceRole("member")
    public R<Void> forgetFact(@PathVariable Long agentId,
                               @PathVariable Long factId,
                               Authentication auth) {
        agentScopeGuard.require(agentId);
        if (!properties.getFact().getForgetEnabled()) {
            return R.fail(410, "Forget is disabled");
        }

        FactEntity fact = factMapper.selectById(factId);
        if (fact == null || !fact.getAgentId().equals(agentId) || fact.getDeleted() == 1) {
            return R.fail("Fact not found");
        }

        // Write forget metadata to canonical source
        String sourceRef = fact.getSourceRef();
        String[] parts = sourceRef.split("#", 2);
        String filename = parts[0];
        String userId = auth != null ? auth.getName() : "unknown";

        WorkspaceFileEntity file = workspaceFileService.getFile(agentId, filename);
        if (file != null && file.getContent() != null) {
            String marker = "> Forgotten: " + LocalDate.now() + " by " + userId;
            String sectionKey = parts.length > 1 ? parts[1] : null;

            String content = file.getContent();
            if (sectionKey != null) {
                // Append marker after the matching section
                String sectionHeader = "## " + sectionKey;
                int idx = content.indexOf(sectionHeader);
                if (idx >= 0) {
                    int nextSection = content.indexOf("\n## ", idx + sectionHeader.length());
                    int insertAt = nextSection > 0 ? nextSection : content.length();
                    content = content.substring(0, insertAt) + "\n" + marker + "\n" + content.substring(insertAt);
                } else {
                    content = content + "\n" + marker + "\n";
                }
            } else {
                content = content + "\n" + marker + "\n";
            }
            workspaceFileService.saveFile(agentId, filename, content);
            // Rebuild projection from the UPDATED canonical content (not stale file object)
            // Forgotten section will be skipped by PatternEntityExtractor
            projectionBuilder.rebuildOne(agentId, filename, content);
        }

        // Do NOT directly write aiworker_fact — let projection rebuild handle visibility.
        // The rebuild will either skip the Forgotten section (removing the fact)
        // or soft-delete it via deleteByAgentIdAndSourceRefNotIn.

        log.info("[Fact] Forgotten fact {} for agent={} by {}", factId, agentId, userId);
        return R.ok(null);
    }

    @Operation(summary = "Submit feedback on a fact (HELPFUL/UNHELPFUL)")
    @PostMapping("/{factId}/feedback")
    @RequireWorkspaceRole("member")
    public R<Void> feedbackFact(@PathVariable Long agentId,
                                 @PathVariable Long factId,
                                 @RequestBody Map<String, String> body) {
        agentScopeGuard.require(agentId);
        String kind = body.get("kind"); // HELPFUL or UNHELPFUL
        if (kind == null || (!kind.equals("HELPFUL") && !kind.equals("UNHELPFUL"))) {
            return R.fail("kind must be HELPFUL or UNHELPFUL");
        }

        FactEntity fact = factMapper.selectById(factId);
        if (fact == null || !fact.getAgentId().equals(agentId) || fact.getDeleted() == 1) {
            return R.fail("Fact not found");
        }

        // Write feedback metadata to the specific canonical section (not file tail)
        String sourceRef = fact.getSourceRef();
        String[] parts = sourceRef.split("#", 2);
        String filename = parts[0];
        String sectionKey = parts.length > 1 ? parts[1] : null;
        WorkspaceFileEntity file = workspaceFileService.getFile(agentId, filename);
        if (file != null && file.getContent() != null) {
            String marker = "> UserFeedback: " + kind + " " + LocalDate.now();
            String content = file.getContent();
            if (sectionKey != null) {
                String sectionHeader = "## " + sectionKey;
                int idx = content.indexOf(sectionHeader);
                if (idx >= 0) {
                    int nextSection = content.indexOf("\n## ", idx + sectionHeader.length());
                    int insertAt = nextSection > 0 ? nextSection : content.length();
                    content = content.substring(0, insertAt) + "\n" + marker + "\n" + content.substring(insertAt);
                } else {
                    content = content + "\n" + marker + "\n";
                }
            } else {
                content = content + "\n" + marker + "\n";
            }
            workspaceFileService.saveFile(agentId, filename, content);
            // Rebuild projection from updated canonical — trust will be derived from metadata
            projectionBuilder.rebuildOne(agentId, filename, content);
        }

        // Do NOT directly write aiworker_fact.trust — let projection rebuild derive it from canonical metadata.
        log.info("[Fact] Feedback {} on fact {} for agent={}", kind, factId, agentId);
        return R.ok(null);
    }

    // ==================== Contradictions ====================

    @Operation(summary = "List unresolved contradictions")
    @GetMapping("/contradictions")
    @RequireWorkspaceRole("member")
    public R<List<FactContradictionEntity>> listContradictions(@PathVariable Long agentId) {
        agentScopeGuard.require(agentId);
        return R.ok(contradictionMapper.selectList(
                new LambdaQueryWrapper<FactContradictionEntity>()
                        .eq(FactContradictionEntity::getAgentId, agentId)
                        .isNull(FactContradictionEntity::getResolution)
                        .eq(FactContradictionEntity::getDeleted, 0)
                        .orderByDesc(FactContradictionEntity::getCreateTime)));
    }

    @Operation(summary = "Resolve a contradiction (KEEP_A / KEEP_B / MERGE / IGNORE)")
    @PostMapping("/contradictions/{contradictionId}/resolve")
    @RequireWorkspaceRole("member")
    public R<Void> resolveContradiction(@PathVariable Long agentId,
                                         @PathVariable Long contradictionId,
                                         @RequestBody Map<String, String> body,
                                         Authentication auth) {
        agentScopeGuard.require(agentId);
        String resolution = body.get("resolution");
        if (resolution == null || !List.of("KEEP_A", "KEEP_B", "MERGE", "IGNORE").contains(resolution)) {
            return R.fail("resolution must be KEEP_A, KEEP_B, MERGE, or IGNORE");
        }

        FactContradictionEntity c = contradictionMapper.selectById(contradictionId);
        if (c == null || !c.getAgentId().equals(agentId)) {
            return R.fail("Contradiction not found");
        }

        c.setResolution(resolution);
        c.setResolvedAt(LocalDateTime.now());
        c.setResolvedBy(auth != null ? auth.getName() : "unknown");
        c.setUpdateTime(LocalDateTime.now());
        contradictionMapper.updateById(c);

        log.info("[Fact] Contradiction {} resolved as {} for agent={}", contradictionId, resolution, agentId);
        return R.ok(null);
    }
}
