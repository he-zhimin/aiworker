package com.aiworker.workflow.runtime;

import com.aiworker.sandbox.SandboxExecRequest;
import com.aiworker.sandbox.SandboxExecResult;
import com.aiworker.sandbox.SandboxProperties;
import com.aiworker.sandbox.SandboxService;
import com.aiworker.workflow.compiler.ir.NodeKind;
import com.aiworker.workflow.compiler.ir.StepMode;
import com.aiworker.workflow.compiler.ir.WorkflowStep;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.Path;

@Component
@ConditionalOnProperty(prefix = "aiworker.sandbox", name = "enabled", havingValue = "true")
public class ScriptWorkflowAdapter implements DagNodeAdapter {
    private final SandboxService sandbox;
    private final RunWorkspaceService runWorkspace;
    private final SandboxProperties properties;
    private final int maxTimeoutSeconds;
    private final ObjectMapper mapper;

    public ScriptWorkflowAdapter(SandboxService sandbox, Path runWorkspaceRoot, SandboxProperties properties) {
        this(sandbox, new RunWorkspaceService(runWorkspaceRoot.toString(), true),
                properties, 300, new ObjectMapper());
    }

    @Autowired
    public ScriptWorkflowAdapter(SandboxService sandbox,
                                 RunWorkspaceService runWorkspace,
                                 SandboxProperties properties,
                                 @Value("${aiworker.workflow.dag-runtime.script-max-timeout-seconds:300}")
                                 int maxTimeoutSeconds, ObjectMapper mapper) {
        this.sandbox = sandbox;
        this.runWorkspace = runWorkspace;
        this.properties = properties;
        this.maxTimeoutSeconds = maxTimeoutSeconds;
        this.mapper = mapper;
    }

    @Override
    public NodeKind nodeKind() {
        return NodeKind.SCRIPT;
    }

    @Override
    public StepResult execute(WorkflowStep step, WorkflowRunContext context, DagExecution execution) {
        if (!properties.isEnabled()) {
            throw new IllegalStateException("script node " + step.name() + " requires the AIWorker sandbox; sandbox is disabled");
        }
        if (maxTimeoutSeconds <= 0) {
            throw new IllegalStateException("script max timeout must be positive: " + maxTimeoutSeconds);
        }
        StepMode.Script script = (StepMode.Script) step.mode();
        Path workspace = runWorkspace.ensure(context.workspaceId(), context.runId());
        int timeout = step.timeoutSecs() == null || step.timeoutSecs() <= 0
                ? Math.min(60, maxTimeoutSeconds) : Math.min(step.timeoutSecs(), maxTimeoutSeconds);
        SandboxExecResult result = sandbox.execute(new SandboxExecRequest(script.command(), workspace, timeout,
                properties.getMemoryBytes(), properties.getCpuQuota(), properties.getPidsLimit()));
        if (result.timedOut()) {
            return StepResult.failed("script node " + step.name() + " timed out after " + timeout + "s");
        }
        if (result.exitCode() != 0) {
            return StepResult.failed("script node " + step.name() + " failed: exitCode=" + result.exitCode()
                    + ", stderr=" + result.stderr());
        }
        try {
            Object value = "json".equals(step.effectiveOutputContentType())
                    ? mapper.readValue(result.stdout(), Object.class) : result.stdout();
            StepResult succeeded = StepResult.succeeded(null, step.effectiveOutputContentType(), value,
                    "script completed: exitCode=0");
            NodeOutputCodec.from(succeeded);
            return succeeded;
        } catch (IOException | IllegalArgumentException e) {
            return StepResult.failed("script node " + step.name() + " produced invalid "
                    + step.effectiveOutputContentType() + " output: " + e.getMessage());
        }
    }
}
