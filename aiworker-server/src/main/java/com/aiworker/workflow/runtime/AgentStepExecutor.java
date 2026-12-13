package com.aiworker.workflow.runtime;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Component;
import com.aiworker.workflow.compiler.PebbleSubsetEvaluator;
import com.aiworker.workflow.compiler.ir.WorkflowStep;
import com.aiworker.workflow.telemetry.RunTelemetryRecorder;

import java.util.UUID;

/**
 * Shared "render prompt → invoke agent → parse output" pipeline reused by
 * the sequential / fan_out / conditional adapters. Centralising this here
 * keeps each adapter file focused on its mode-specific dispatch logic
 * (skip-on-condition, merge semantics) instead of repeating prompt rendering
 * and content-type parsing.
 */
@Component
public class AgentStepExecutor {

    private static final String TEXT = "text";
    private static final String JSON = "json";

    private final AgentInvoker agentInvoker;
    private final PebbleSubsetEvaluator pebble;
    private final PayloadStore payloadStore;
    private final ObjectMapper objectMapper;
    private final RunTelemetryRecorder telemetry;

    public AgentStepExecutor(AgentInvoker agentInvoker,
                             PebbleSubsetEvaluator pebble,
                             PayloadStore payloadStore,
                             ObjectMapper objectMapper,
                             RunTelemetryRecorder telemetry) {
        this.agentInvoker = agentInvoker;
        this.pebble = pebble;
        this.payloadStore = payloadStore;
        this.objectMapper = objectMapper;
        this.telemetry = telemetry;
    }

    /**
     * Resolve the agent, render the prompt with the current run context,
     * invoke the agent, parse the response according to {@code outputContentType},
     * and write the payload through the store. Returns a succeeded result on
     * the happy path and a failed result when any step in the chain throws.
     */
    public StepResult run(WorkflowStep step, WorkflowRunContext context) {
        Long agentId = resolveAgentId(step, context.workspaceId());
        if (agentId == null) {
            return StepResult.failed("agent not resolvable for step '" + step.name()
                    + "': agentName=" + step.agentName() + " agentId=" + step.agentId());
        }

        String prompt;
        try {
            prompt = renderPrompt(step, context);
        } catch (Exception e) {
            return StepResult.failed("prompt render failed for step '" + step.name()
                    + "': " + e.getMessage());
        }

        String conversationId = "wf-run-" + context.runId() + "-step-" + step.name()
                + "-" + UUID.randomUUID();
        AgentInvocation invocation;
        long startedNanos = System.nanoTime();
        WorkflowBranchContextRegistry.register(conversationId, context);
        try {
            invocation = agentInvoker.invokeWithUsage(agentId, prompt, conversationId);
            if (invocation == null) invocation = new AgentInvocation("", 0, 0, 0, 0, 0, null, null);
        } catch (Exception e) {
            long durationMs = elapsedMs(startedNanos);
            try {
                telemetry.recordLlm(context.runId(), context.workspaceId(), step.name(),
                        null, null, null, durationMs, "AGENT_ERROR", e.getMessage());
            } catch (RuntimeException ignored) {
                // telemetry must never fail the step
            }
            return StepResult.failed("agent invocation failed for step '" + step.name()
                    + "': " + e.getMessage());
        } finally {
            WorkflowBranchContextRegistry.clear(conversationId);
        }
        long durationMs = elapsedMs(startedNanos);

        String response = invocation.content() == null ? "" : invocation.content();
        StepResult.StepUsage usage = new StepResult.StepUsage(
                invocation.promptTokens(), invocation.completionTokens(),
                invocation.cacheReadTokens(), invocation.cacheWriteTokens(),
                invocation.reasoningTokens(), invocation.runtimeModel(), invocation.runtimeProvider());
        try {
            telemetry.recordLlm(context.runId(), context.workspaceId(), step.name(),
                    invocation.runtimeProvider(), invocation.runtimeModel(), invocation.usageTokens(),
                    durationMs, null, null);
        } catch (RuntimeException ignored) {
            // telemetry must never fail the step
        }

        String contentType = step.effectiveOutputContentType();
        try {
            Object parsedValue = parseResponse(response, contentType);
            String payloadUri = (TEXT.equals(contentType))
                    ? payloadStore.storeString(context.workspaceId(), response, "text/plain")
                    : payloadStore.storeString(context.workspaceId(), response, "application/json");
            String summary = summarise(response);
            return StepResult.succeeded(payloadUri, contentType, parsedValue, summary, usage);
        } catch (Exception e) {
            return StepResult.failed("output parse failed for step '" + step.name()
                    + "' (contentType=" + contentType + "): " + e.getMessage());
        }
    }

    private static long elapsedMs(long startedNanos) {
        return Math.max(0L, (System.nanoTime() - startedNanos) / 1_000_000L);
    }

    private Long resolveAgentId(WorkflowStep step, long workspaceId) {
        if (step.agentId() != null) return step.agentId();
        if (step.agentName() != null && !step.agentName().isBlank()) {
            return agentInvoker.resolveAgentId(workspaceId, step.agentName());
        }
        return null;
    }

    private String renderPrompt(WorkflowStep step, WorkflowRunContext context) {
        if (step.promptTemplate() == null || step.promptTemplate().isBlank()) {
            return "";
        }
        var compiled = pebble.parseTemplate(step.promptTemplate());
        return pebble.evaluateAsString(compiled, context.templateContext());
    }

    private Object parseResponse(String response, String contentType) throws Exception {
        if (JSON.equals(contentType)) {
            // Permissive: agents often wrap JSON in ```json fences.
            String cleaned = stripCodeFence(response);
            return objectMapper.readValue(cleaned, Object.class);
        }
        return response;
    }

    private static String stripCodeFence(String s) {
        String trimmed = s.trim();
        if (trimmed.startsWith("```")) {
            int firstNewline = trimmed.indexOf('\n');
            int lastFence = trimmed.lastIndexOf("```");
            if (firstNewline > 0 && lastFence > firstNewline) {
                return trimmed.substring(firstNewline + 1, lastFence).trim();
            }
        }
        return trimmed;
    }

    private static String summarise(String response) {
        if (response == null || response.isBlank()) return "";
        String oneLine = response.replaceAll("\\s+", " ").trim();
        return oneLine.length() <= 256 ? oneLine : oneLine.substring(0, 253) + "...";
    }
}
