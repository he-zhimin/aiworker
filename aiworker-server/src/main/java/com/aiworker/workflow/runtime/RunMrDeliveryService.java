package com.aiworker.workflow.runtime;

import com.aiworker.codeproject.model.CodeProjectEntity;
import com.aiworker.codeproject.pr.PullRequestProvider;
import com.aiworker.codeproject.pr.PullRequestProviderFactory;
import com.aiworker.codeproject.pr.PullRequestResult;
import com.aiworker.codeproject.pr.PullRequestSpec;
import com.aiworker.codeproject.service.CodeProjectService;
import com.aiworker.security.credentials.CredentialResolver;
import com.aiworker.workflow.model.WorkflowRunEntity;
import com.aiworker.workflow.repository.WorkflowRunMapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * On approval, creates and merges the final MR using the branch context that
 * was frozen when the run started. Missing provider/token is a no-op with a
 * warning so approval itself never fails because delivery is not configured.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class RunMrDeliveryService {

    private final WorkflowRunMapper runMapper;
    private final PayloadStore payloadStore;
    private final CodeProjectService codeProjectService;
    private final PullRequestProviderFactory providerFactory;
    private final CredentialResolver credentialResolver;
    private final ObjectMapper objectMapper;

    public void deliver(long runId) {
        WorkflowRunEntity run = runMapper.selectById(runId);
        if (run == null || run.getInitialInputRef() == null) return;

        Map<String, Object> inputs = payloadStore.readJson(run.getInitialInputRef(), Map.class);
        if (inputs == null || inputs.isEmpty()) return;

        CodeProjectEntity project = resolveProject(inputs, run.getWorkspaceId());
        if (project == null || project.getProvider() == null || project.getProvider().isBlank()
                || "none".equalsIgnoreCase(project.getProvider())) {
            return;
        }

        String source = firstText(inputs, "testBranch", "branch", "integrateBranch");
        String target = firstText(inputs, "targetBranch", "target_branch");
        if (isBlank(source) || isBlank(target) || source.equals(target)) {
            log.warn("[run-mr] run {} skipped: source/target branch missing or equal", runId);
            return;
        }

        Map<String, Object> meta = readMeta(run.getTriggeredMeta());
        if (meta.get("mr_number") != null) {
            log.info("[run-mr] run {} already delivered MR #{}", runId, meta.get("mr_number"));
            return;
        }

        PullRequestProvider provider = providerFactory.resolve(project);
        if (provider == null) {
            log.warn("[run-mr] unsupported provider {} for project {}", project.getProvider(), project.getSlug());
            return;
        }
        String token = credentialResolver.prToken(run.getWorkspaceId(), project.getId());
        if (isBlank(token)) {
            log.warn("[run-mr] no PR token configured for workspace {} / project {}",
                    run.getWorkspaceId(), project.getId());
            return;
        }

        String requirement = firstText(inputs, "requirement", "input");
        String title = "SRM deliver run " + runId;
        if (!isBlank(requirement)) {
            title = requirement.length() > 80 ? requirement.substring(0, 80) + "…" : requirement;
        }
        PullRequestSpec spec = new PullRequestSpec(source, target, title,
                "Frozen branch context from workflow run " + runId
                        + ". Source: " + source + " → target: " + target);

        PullRequestResult created = provider.create(project, spec, token);
        if (!created.success()) {
            log.warn("[run-mr] run {} MR create failed: {}", runId, created.error());
            return;
        }
        PullRequestResult merged = provider.merge(project, created.number(), token);
        meta.put("mr_number", created.number());
        meta.put("mr_url", created.url());
        meta.put("mr_merged", merged.success());
        if (!merged.success()) {
            meta.put("mr_merge_error", merged.error());
            log.warn("[run-mr] run {} MR #{} created but merge failed: {}",
                    runId, created.number(), merged.error());
        }
        try {
            run.setTriggeredMeta(objectMapper.writeValueAsString(meta));
            runMapper.updateById(run);
        } catch (Exception e) {
            log.warn("[run-mr] run {} failed to persist MR meta: {}", runId, e.getMessage());
        }
    }

    private CodeProjectEntity resolveProject(Map<String, Object> inputs, long workspaceId) {
        Object pid = inputs.get("projectId");
        if (pid != null && !String.valueOf(pid).isBlank()) {
            try {
                return codeProjectService.requireInWorkspace(Long.valueOf(String.valueOf(pid)), workspaceId);
            } catch (NumberFormatException ignored) {
                // fall through to repository lookup
            }
        }
        Object repo = inputs.get("repository");
        return repo == null ? null
                : codeProjectService.findByWorkspaceAndRepoUrl(workspaceId, String.valueOf(repo));
    }

    private Map<String, Object> readMeta(String json) {
        if (json == null || json.isBlank()) return new LinkedHashMap<>();
        try {
            Map<String, Object> parsed = objectMapper.readValue(json, Map.class);
            return parsed == null ? new LinkedHashMap<>() : new LinkedHashMap<>(parsed);
        } catch (Exception e) {
            return new LinkedHashMap<>();
        }
    }

    private static String firstText(Map<String, Object> inputs, String... keys) {
        for (String key : keys) {
            Object value = inputs.get(key);
            if (value != null && !String.valueOf(value).isBlank()) return String.valueOf(value);
        }
        return null;
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}
