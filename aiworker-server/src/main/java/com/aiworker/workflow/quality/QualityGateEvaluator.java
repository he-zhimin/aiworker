package com.aiworker.workflow.quality;

import com.aiworker.agent.quality.AgentQualityGateService;
import com.aiworker.agent.quality.model.AgentQualityGateEntity;
import com.aiworker.hook.event.WorkflowGateEvent;
import com.aiworker.workflow.compiler.ir.WorkflowStep;
import com.aiworker.workflow.runtime.RunWorkspaceService;
import com.aiworker.workflow.runtime.WorkflowEventService;
import com.aiworker.workflow.runtime.WorkflowLease;
import com.aiworker.workflow.telemetry.RunTelemetryRecorder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;

import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;

/**
 * Evaluates the quality gates an agent declared for a workflow stage.
 *
 * <p>Gates run in {@code sort_order}. Command gates execute in the sandbox
 * (fail-closed when the sandbox is disabled); manual gates pause the run
 * for an operator; MR gates stay blocked until the Phase 5 integration
 * exists. Every outcome is appended to the run event log and mirrored as
 * a {@link WorkflowGateEvent} hook event.
 */
@Service
public class QualityGateEvaluator {

    private static final Logger log = LoggerFactory.getLogger(QualityGateEvaluator.class);
    private static final Set<String> STAGES = Set.of("after_execution", "before_publish");
    private static final int MAX_STDERR = 200;

    private final AgentQualityGateService gates;
    private final RunWorkspaceService runWorkspace;
    private final WorkflowEventService events;
    private final ApplicationEventPublisher publisher;
    private final Supplier<GateCommandExecutor> commandExecutor;
    private final Supplier<RunDeliveryPort> deliveries;
    private final Supplier<RunTelemetryRecorder> telemetryRecorder;

    @Autowired
    public QualityGateEvaluator(AgentQualityGateService gates,
                                RunWorkspaceService runWorkspace,
                                WorkflowEventService events,
                                ApplicationEventPublisher publisher,
                                ObjectProvider<GateCommandExecutor> executorProvider,
                                ObjectProvider<RunDeliveryPort> deliveryProvider,
                                ObjectProvider<RunTelemetryRecorder> telemetryProvider) {
        this(gates, runWorkspace, events, publisher,
                executorProvider::getIfAvailable, deliveryProvider::getIfAvailable,
                telemetryProvider::getIfAvailable);
    }

    public QualityGateEvaluator(AgentQualityGateService gates,
                                RunWorkspaceService runWorkspace,
                                WorkflowEventService events,
                                ApplicationEventPublisher publisher,
                                Supplier<GateCommandExecutor> commandExecutor) {
        this(gates, runWorkspace, events, publisher, commandExecutor, () -> null, () -> null);
    }

    public QualityGateEvaluator(AgentQualityGateService gates,
                                RunWorkspaceService runWorkspace,
                                WorkflowEventService events,
                                ApplicationEventPublisher publisher,
                                Supplier<GateCommandExecutor> commandExecutor,
                                Supplier<RunDeliveryPort> deliveries) {
        this(gates, runWorkspace, events, publisher, commandExecutor, deliveries, () -> null);
    }

    public QualityGateEvaluator(AgentQualityGateService gates,
                                RunWorkspaceService runWorkspace,
                                WorkflowEventService events,
                                ApplicationEventPublisher publisher,
                                Supplier<GateCommandExecutor> commandExecutor,
                                Supplier<RunDeliveryPort> deliveries,
                                Supplier<RunTelemetryRecorder> telemetryRecorder) {
        this.gates = gates;
        this.runWorkspace = runWorkspace;
        this.events = events;
        this.publisher = publisher;
        this.commandExecutor = commandExecutor;
        this.deliveries = deliveries;
        this.telemetryRecorder = telemetryRecorder;
    }

    public GateDecision evaluate(WorkflowLease lease, WorkflowStep step, String stage) {
        if (stage == null || !STAGES.contains(stage)) {
            throw new IllegalArgumentException("unknown quality gate stage: " + stage);
        }
        List<AgentQualityGateEntity> active = resolveGates(step, lease.workspaceId(), stage);
        if (active.isEmpty()) {
            return GateDecision.pass();
        }
        Path runDir = runWorkspace.ensure(lease.workspaceId(), lease.runId());

        for (AgentQualityGateEntity gate : active) {
            long startedNanos = System.nanoTime();
            String mode = normalize(gate.getMode());
            if ("manual".equals(mode)) {
                record(lease, step, stage, gate, "gate_paused", Map.of(), null, startedNanos);
                return blocked(gate, true, "manual gate awaiting approval: " + gate.getName());
            }
            if ("mr".equals(mode)) {
                RunDeliveryPort port = deliveries.get();
                if (port == null) {
                    String message = "mr gate requires delivery tracking: runId=" + lease.runId()
                            + ", gate=" + gate.getName();
                    record(lease, step, stage, gate, "gate_failed", Map.of("reason", message), null, startedNanos);
                    return blocked(gate, false, message);
                }
                List<RunDeliveryPort.DeliveryState> linked =
                        port.deliveriesForRun(lease.workspaceId(), lease.runId());
                if (linked.isEmpty()) {
                    String message = "mr gate requires a linked delivery: runId=" + lease.runId()
                            + ", gate=" + gate.getName();
                    record(lease, step, stage, gate, "gate_failed", Map.of("reason", message), null, startedNanos);
                    return blocked(gate, false, message);
                }
                long open = linked.stream().filter(d -> !d.merged()).count();
                if (open > 0) {
                    String message = "mr gate waiting for merged deliveries: runId=" + lease.runId()
                            + ", open=" + open + ", gate=" + gate.getName();
                    record(lease, step, stage, gate, "gate_failed", Map.of("reason", message), null, startedNanos);
                    return blocked(gate, false, message);
                }
                record(lease, step, stage, gate, "gate_passed", Map.of("deliveries", linked.size()), null,
                        startedNanos);
                continue;
            }

            GateCommandExecutor executor = commandExecutor.get();
            if (executor == null) {
                String message = "sandbox disabled; cannot run command gate " + gate.getName();
                record(lease, step, stage, gate, "gate_failed",
                        Map.of("reason", "sandbox disabled"), null, startedNanos);
                return blocked(gate, false, message);
            }

            Path cwd = "repositories".equals(normalize(gate.getExecutionScope()))
                    ? runDir.resolve("repos")
                    : runDir;
            int timeout = gate.getTimeoutSecs() == null || gate.getTimeoutSecs() <= 0
                    ? 60 : gate.getTimeoutSecs();
            GateCommandResult result;
            try {
                result = executor.run(cwd, gate.getCommandText(), timeout);
            } catch (RuntimeException e) {
                String message = "gate failed: " + gate.getName() + ", error=" + e.getMessage();
                record(lease, step, stage, gate, "gate_failed", Map.of("reason", safe(e.getMessage())), null,
                        startedNanos);
                return blocked(gate, false, message);
            }
            if (result == null) {
                String message = "gate failed: " + gate.getName() + ", error=no execution result";
                record(lease, step, stage, gate, "gate_failed", Map.of("reason", "no execution result"), null,
                        startedNanos);
                return blocked(gate, false, message);
            }
            if (result.timedOut() || result.exitCode() != 0) {
                String message = "gate failed: " + gate.getName() + ", exitCode=" + result.exitCode()
                        + ", timedOut=" + result.timedOut() + ", stderr=" + abbreviate(result.stderr());
                record(lease, step, stage, gate, "gate_failed",
                        Map.of("exitCode", result.exitCode(), "timedOut", result.timedOut()),
                        result.exitCode(), startedNanos);
                return blocked(gate, false, message);
            }
            record(lease, step, stage, gate, "gate_passed",
                    Map.of("exitCode", result.exitCode()), result.exitCode(), startedNanos);
        }
        return GateDecision.pass();
    }

    private List<AgentQualityGateEntity> resolveGates(WorkflowStep step, long workspaceId, String stage) {
        if (step.agentId() != null) {
            return gates.activeFor(step.agentId(), workspaceId, stage);
        }
        if (step.agentName() != null && !step.agentName().isBlank()) {
            return gates.activeForName(step.agentName(), workspaceId, stage);
        }
        return List.of();
    }

    private GateDecision blocked(AgentQualityGateEntity gate, boolean requiresHuman, String message) {
        return new GateDecision(true, requiresHuman, gate.getOnFailure(), message,
                gate.getId(), gate.getName());
    }

    private void record(WorkflowLease lease, WorkflowStep step, String stage,
                        AgentQualityGateEntity gate, String action,
                        Map<String, Object> extra, Integer exitCode, long startedNanos) {
        Map<String, Object> payload = new HashMap<>();
        payload.put("gateId", gate.getId());
        payload.put("gateName", gate.getName());
        payload.put("gateStage", stage);
        payload.put("gateMode", normalize(gate.getMode()));
        if (step.agentId() != null) payload.put("agentId", step.agentId());
        if (gate.getOnFailure() != null) payload.put("onFailure", gate.getOnFailure());
        payload.put("generation", lease.generation());
        payload.putAll(extra);
        try {
            events.append(lease, action, step.name(), payload);
        } catch (RuntimeException e) {
            log.warn("quality gate event append failed for run {} gate {}: {}",
                    lease.runId(), gate.getName(), e.getMessage());
        }
        try {
            publisher.publishEvent(WorkflowGateEvent.of(action, lease.workspaceId(), lease.runId(),
                    step.agentId(), lease.generation(), gate.getId(), gate.getName(), payload));
        } catch (RuntimeException e) {
            log.warn("quality gate hook publish failed for run {} gate {}: {}",
                    lease.runId(), gate.getName(), e.getMessage());
        }
        try {
            RunTelemetryRecorder recorder = telemetryRecorder.get();
            if (recorder != null) {
                long durationMs = Math.max(0L, (System.nanoTime() - startedNanos) / 1_000_000L);
                recorder.recordGate(lease, step.name(), gate.getId(), gate.getName(), stage, action, durationMs);
            }
        } catch (RuntimeException e) {
            log.warn("quality gate telemetry failed for run {} gate {}: {}",
                    lease.runId(), gate.getName(), e.getMessage());
        }
    }

    private static String normalize(String value) {
        return value == null ? "" : value.trim().toLowerCase(Locale.ROOT);
    }

    private static String abbreviate(String value) {
        if (value == null) return "";
        String trimmed = value.trim();
        return trimmed.length() <= MAX_STDERR ? trimmed : trimmed.substring(0, MAX_STDERR) + "...";
    }

    private static String safe(String value) {
        return value == null ? "" : value;
    }
}
