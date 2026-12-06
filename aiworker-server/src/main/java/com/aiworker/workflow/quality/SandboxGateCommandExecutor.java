package com.aiworker.workflow.quality;

import com.aiworker.sandbox.SandboxExecRequest;
import com.aiworker.sandbox.SandboxExecResult;
import com.aiworker.sandbox.SandboxProperties;
import com.aiworker.sandbox.SandboxService;

import java.nio.file.Path;

/** Executes gate commands through the configured Docker sandbox. */
public class SandboxGateCommandExecutor implements GateCommandExecutor {

    private final SandboxService sandbox;
    private final SandboxProperties properties;

    public SandboxGateCommandExecutor(SandboxService sandbox, SandboxProperties properties) {
        this.sandbox = sandbox;
        this.properties = properties;
    }

    @Override
    public GateCommandResult run(Path workspace, String command, int timeoutSecs) {
        SandboxExecResult result = sandbox.execute(new SandboxExecRequest(command, workspace, timeoutSecs,
                properties.getMemoryBytes(), properties.getCpuQuota(), properties.getPidsLimit()));
        return new GateCommandResult(result.exitCode(), result.timedOut(), result.stdout(), result.stderr());
    }
}
