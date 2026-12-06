package com.aiworker.workflow.api;

import com.aiworker.audit.service.AuditEventService;
import com.aiworker.sandbox.SandboxExecRequest;
import com.aiworker.sandbox.SandboxExecResult;
import com.aiworker.sandbox.SandboxProperties;
import com.aiworker.sandbox.SandboxService;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/**
 * Admin terminal for a run workspace. Execution is fail-closed on the Docker
 * sandbox: when no sandbox bean exists the call is refused rather than run on
 * the host. The audit trail records operator, run id, the command's SHA-256
 * and the outcome — never the command text.
 */
@Service
public class RunTerminalService {

    public static final int MAX_TIMEOUT_SECONDS = 120;
    public static final String AUDIT_ACTION = "workflow.run.terminal.exec";

    private final ObjectProvider<SandboxService> sandbox;
    private final SandboxProperties properties;
    private final AuditEventService audit;

    public RunTerminalService(ObjectProvider<SandboxService> sandbox,
                              SandboxProperties properties,
                              AuditEventService audit) {
        this.sandbox = sandbox;
        this.properties = properties;
        this.audit = audit;
    }

    public record TerminalResult(int exitCode, String stdout, String stderr, boolean timedOut) {
    }

    public TerminalResult execute(long runId, long workspaceId, Path runDir, String command, Integer timeoutSecs) {
        if (command == null || command.isBlank()) {
            throw new IllegalArgumentException("terminal command is required: runId=" + runId
                    + ", workspaceId=" + workspaceId);
        }
        SandboxService service = sandbox.getIfAvailable();
        if (service == null) {
            throw new IllegalStateException("terminal requires the Docker sandbox: "
                    + "set aiworker.sandbox.enabled=true; runId=" + runId + ", workspaceId=" + workspaceId);
        }
        int timeout = timeoutSecs == null || timeoutSecs <= 0 ? MAX_TIMEOUT_SECONDS
                : Math.min(timeoutSecs, MAX_TIMEOUT_SECONDS);
        long started = System.nanoTime();
        SandboxExecResult result = service.execute(new SandboxExecRequest(command, runDir, timeout,
                properties.getMemoryBytes(), properties.getCpuQuota(), properties.getPidsLimit()));
        long durationMs = (System.nanoTime() - started) / 1_000_000L;
        recordAudit(runId, workspaceId, command, result, durationMs);
        return new TerminalResult(result.exitCode(), result.stdout(), result.stderr(), result.timedOut());
    }

    private void recordAudit(long runId, long workspaceId, String command,
                             SandboxExecResult result, long durationMs) {
        String detail = "{\"workspaceId\":" + workspaceId
                + ",\"commandSha256\":\"" + sha256(command) + "\""
                + ",\"exitCode\":" + result.exitCode()
                + ",\"timedOut\":" + result.timedOut()
                + ",\"durationMs\":" + durationMs + "}";
        try {
            audit.recordSync(AUDIT_ACTION, "WORKFLOW_RUN", String.valueOf(runId),
                    "terminal:" + runId, detail);
        } catch (RuntimeException ignored) {
            // audit must not turn a completed terminal call into an error response
        }
    }

    static String sha256(String text) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }
}
