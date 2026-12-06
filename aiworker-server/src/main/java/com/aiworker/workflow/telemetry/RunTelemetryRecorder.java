package com.aiworker.workflow.telemetry;

import com.aiworker.cost.model.UsageTokens;
import com.aiworker.workflow.model.WorkflowRunEntity;
import com.aiworker.workflow.repository.WorkflowRunMapper;
import com.aiworker.workflow.runtime.WorkflowLease;
import com.aiworker.workflow.telemetry.model.RunTelemetryEntity;
import com.aiworker.workflow.telemetry.repository.RunTelemetryMapper;
import com.baomidou.mybatisplus.core.toolkit.IdWorker;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Writes the unified telemetry rows. Recording is best-effort: a failed
 * insert is logged and swallowed so observability never aborts a healthy
 * run. Tool rows are attributed by parsing the workflow conversation id
 * ({@code wf-run-<runId>-step-<node>-<uuid>}); conversations outside the
 * workflow runtime are ignored.
 */
@Service
public class RunTelemetryRecorder {

    private static final Logger log = LoggerFactory.getLogger(RunTelemetryRecorder.class);
    private static final Pattern WORKFLOW_CONVERSATION = Pattern.compile("^wf-run-(\\d+)-step-(.+)$");
    private static final Pattern TRAILING_UUID = Pattern.compile(
            "-[0-9a-fA-F]{8}(?:-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}$");
    private static final Pattern SECRET = Pattern.compile(
            "(?i)((?:api[_-]?key|access[_-]?token|token|password|secret|authorization)\\s*[=:]\\s*)\\S+");
    private static final int MAX_ERROR_LENGTH = 500;

    private final RunTelemetryMapper telemetry;
    private final WorkflowRunMapper runs;

    public RunTelemetryRecorder(RunTelemetryMapper telemetry, WorkflowRunMapper runs) {
        this.telemetry = telemetry;
        this.runs = runs;
    }

    public RunTelemetryEntity recordLlm(long runId, long workspaceId, String nodeName,
                                        String provider, String model, UsageTokens tokens,
                                        long durationMs, String errorType, String errorMessage) {
        RunTelemetryEntity row = base(workspaceId, runId, TelemetryCategory.LLM);
        row.setNodeName(cut(nodeName, 128));
        row.setProvider(cut(provider, 100));
        row.setModel(cut(model, 200));
        if (tokens != null) {
            row.setPromptTokens(tokens.prompt());
            row.setCompletionTokens(tokens.completion());
            row.setCacheReadTokens(tokens.cacheRead());
            row.setCacheWriteTokens(tokens.cacheWrite());
            row.setReasoningTokens(tokens.reasoning());
        }
        row.setDurationMs(durationMs);
        row.setState(errorType == null ? "succeeded" : "failed");
        row.setErrorType(cut(errorType, 64));
        row.setErrorMessage(sanitize(errorMessage));
        return save(row);
    }

    public RunTelemetryEntity recordTool(String conversationId, String toolName, String argsHash,
                                          long durationMs, boolean success, String errorType) {
        String runIdText = workflowRunId(conversationId);
        if (runIdText == null) {
            return null;
        }
        long runId = Long.parseLong(runIdText);
        WorkflowRunEntity run = runs.selectById(runId);
        if (run == null || run.getWorkspaceId() == null) {
            log.debug("telemetry skipped: unknown workflow run {}", runId);
            return null;
        }
        RunTelemetryEntity row = base(run.getWorkspaceId(), runId, TelemetryCategory.TOOL);
        row.setNodeName(cut(workflowNodeName(conversationId), 128));
        row.setToolName(cut(toolName, 200));
        row.setArgsHash(cut(argsHash, 64));
        row.setDurationMs(durationMs);
        row.setState(success ? "succeeded" : "failed");
        row.setErrorType(cut(errorType, 64));
        return save(row);
    }

    public RunTelemetryEntity recordGate(WorkflowLease lease, String nodeName, Long gateId,
                                          String gateName, String stage, String outcome,
                                          long durationMs) {
        RunTelemetryEntity row = base(lease.workspaceId(), lease.runId(), TelemetryCategory.GATE);
        row.setNodeName(cut(nodeName, 128));
        row.setGateId(gateId);
        row.setGateName(cut(gateName, 128));
        row.setPhase(cut(stage, 32));
        row.setState(cut(outcome, 24));
        row.setDurationMs(durationMs);
        return save(row);
    }

    public RunTelemetryEntity recordRun(WorkflowLease lease, String state, long totalMs, long queueWaitMs) {
        RunTelemetryEntity row = base(lease.workspaceId(), lease.runId(), TelemetryCategory.RUN);
        row.setState(cut(state, 24));
        row.setDurationMs(totalMs);
        row.setQueueWaitMs(queueWaitMs);
        return save(row);
    }

    static String workflowRunId(String conversationId) {
        Matcher matcher = WORKFLOW_CONVERSATION.matcher(conversationId == null ? "" : conversationId);
        return matcher.matches() ? matcher.group(1) : null;
    }

    static String workflowNodeName(String conversationId) {
        Matcher matcher = WORKFLOW_CONVERSATION.matcher(conversationId == null ? "" : conversationId);
        if (!matcher.matches()) return null;
        return TRAILING_UUID.matcher(matcher.group(2)).replaceFirst("");
    }

    static String sanitize(String message) {
        if (message == null) return null;
        String masked = SECRET.matcher(message).replaceAll("$1***");
        return masked.length() <= MAX_ERROR_LENGTH ? masked : masked.substring(0, MAX_ERROR_LENGTH);
    }

    private RunTelemetryEntity base(long workspaceId, long runId, TelemetryCategory category) {
        RunTelemetryEntity row = new RunTelemetryEntity();
        row.setId(IdWorker.getId());
        row.setWorkspaceId(workspaceId);
        row.setRunId(runId);
        row.setCategory(category);
        row.setPromptTokens(0L);
        row.setCompletionTokens(0L);
        row.setCacheReadTokens(0L);
        row.setCacheWriteTokens(0L);
        row.setReasoningTokens(0L);
        row.setDurationMs(0L);
        row.setQueueWaitMs(0L);
        row.setCreateTime(Instant.now());
        return row;
    }

    private RunTelemetryEntity save(RunTelemetryEntity row) {
        try {
            telemetry.insert(row);
        } catch (RuntimeException e) {
            log.warn("telemetry insert failed: category={} runId={} node={} error={}",
                    row.getCategory(), row.getRunId(), row.getNodeName(), e.getMessage());
        }
        return row;
    }

    private static String cut(String value, int max) {
        if (value == null) return null;
        return value.length() <= max ? value : value.substring(0, max);
    }
}
