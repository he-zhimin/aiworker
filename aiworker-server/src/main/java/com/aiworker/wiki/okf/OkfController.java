package com.aiworker.wiki.okf;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import com.aiworker.auth.service.AgentScopeGuard;
import com.aiworker.common.result.R;
import com.aiworker.exception.aiworkerException;
import com.aiworker.workspace.core.annotation.RequireWorkspaceRole;
import com.aiworker.wiki.model.WikiKnowledgeBaseEntity;
import com.aiworker.wiki.okf.dto.OkfImportResult;
import com.aiworker.wiki.okf.dto.OkfLintIssue;
import com.aiworker.wiki.okf.dto.OkfSearchResult;
import com.aiworker.wiki.service.WikiKnowledgeBaseService;

import java.nio.charset.StandardCharsets;
import java.util.List;
import com.aiworker.workspace.core.config.WorkspaceDefaults;

/**
 * OKF (Open Knowledge Format) bundle endpoints for a knowledge base.
 *
 * <p>All routes are KB-scoped and enforce the same workspace + agent-scope
 * checks as {@code WikiController.verifyKBWorkspace}.
 */
@Slf4j
@Tag(name = "Wiki OKF")
@RestController
@RequestMapping("/api/v1/wiki/knowledge-bases/{kbId}/okf")
@RequiredArgsConstructor
public class OkfController {

    private static final long MAX_UPLOAD_BYTES = 64L * 1024 * 1024;

    private final WikiKnowledgeBaseService kbService;
    private final AgentScopeGuard agentScopeGuard;
    private final OkfBundleExporter exporter;
    private final OkfBundleImporter importer;
    private final OkfLintService lintService;
    private final OkfConceptSearchService conceptSearchService;

    @Operation(summary = "导出 OKF concept bundle（zip）")
    @RequireWorkspaceRole("viewer")
    @GetMapping("/export")
    public ResponseEntity<byte[]> export(
            @PathVariable Long kbId,
            @RequestHeader(value = "X-Workspace-Id", required = false) Long workspaceId) {
        verifyKBWorkspace(kbId, workspaceId);
        WikiKnowledgeBaseEntity kb = kbService.getById(kbId);
        byte[] zip = exporter.exportZip(kbId);
        String filename = OkfMarkdown.safeSegment(kb != null ? kb.getName() : "knowledge-base") + "-okf.zip";
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_OCTET_STREAM);
        headers.setContentDisposition(ContentDisposition.attachment()
                .filename(filename, StandardCharsets.UTF_8)
                .build());
        return ResponseEntity.ok().headers(headers).body(zip);
    }

    @Operation(summary = "导入 OKF concept bundle（zip/md）")
    @RequireWorkspaceRole("member")
    @PostMapping(value = "/import", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public R<OkfImportResult> importBundle(
            @PathVariable Long kbId,
            @RequestHeader(value = "X-Workspace-Id", required = false) Long workspaceId,
            @RequestParam("file") MultipartFile file) {
        verifyKBWorkspace(kbId, workspaceId);
        if (file == null || file.isEmpty()) {
            throw new aiworkerException(400, "上传文件为空");
        }
        if (file.getSize() > MAX_UPLOAD_BYTES) {
            throw new aiworkerException(400, "OKF bundle 超过 64MB 限制");
        }
        try {
            return R.ok(importer.importBundle(kbId, file.getOriginalFilename(), file.getBytes()));
        } catch (Exception e) {
            log.warn("[OKF] Import failed kb={}: {}", kbId, e.getMessage());
            throw new aiworkerException(400, "OKF 导入失败: " + e.getMessage());
        }
    }

    @Operation(summary = "OKF bundle 健康检查")
    @RequireWorkspaceRole("viewer")
    @GetMapping("/lint")
    public R<List<OkfLintIssue>> lint(
            @PathVariable Long kbId,
            @RequestHeader(value = "X-Workspace-Id", required = false) Long workspaceId) {
        verifyKBWorkspace(kbId, workspaceId);
        return R.ok(lintService.lint(kbId));
    }

    @Operation(summary = "概念优先检索预览")
    @RequireWorkspaceRole("viewer")
    @GetMapping("/concepts/search")
    public R<OkfSearchResult> searchConcepts(
            @PathVariable Long kbId,
            @RequestHeader(value = "X-Workspace-Id", required = false) Long workspaceId,
            @RequestParam("q") String query,
            @RequestParam(value = "limit", defaultValue = "8") int limit) {
        verifyKBWorkspace(kbId, workspaceId);
        return R.ok(conceptSearchService.search(kbId, query, Math.min(Math.max(limit, 1), 50)));
    }

    private void verifyKBWorkspace(Long kbId, Long headerWorkspaceId) {
        WikiKnowledgeBaseEntity kb = kbService.getById(kbId);
        if (kb == null) {
            throw new aiworkerException(404, "Knowledge base not found");
        }
        long wsId = WorkspaceDefaults.orDefault(headerWorkspaceId);
        if (kb.getWorkspaceId() != null && !kb.getWorkspaceId().equals(wsId)) {
            throw new aiworkerException("err.common.wrong_workspace", 403, "资源不属于当前工作区");
        }
        if (kb.getAgentId() != null) {
            agentScopeGuard.require(kb.getAgentId());
        }
    }
}