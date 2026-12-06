package com.aiworker.workflow.runtime;

import com.aiworker.sandbox.SandboxExecRequest;
import com.aiworker.sandbox.SandboxExecResult;
import com.aiworker.sandbox.SandboxProperties;
import com.aiworker.sandbox.SandboxService;
import com.aiworker.sandbox.SandboxAutoConfiguration;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import com.aiworker.workflow.compiler.ir.NodeKind;
import com.aiworker.workflow.compiler.ir.StepMode;
import com.aiworker.workflow.compiler.ir.WorkflowStep;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;

import java.nio.file.Files;
import java.nio.file.Path;
import java.io.IOException;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class DagBuiltInAdaptersTest {

    @TempDir Path root;

    @Test
    void scriptUsesSandboxAndMapsNonZeroExitToFailure() {
        SandboxService sandbox = request -> new SandboxExecResult(2, "out", "bad", false);
        ScriptWorkflowAdapter adapter = new ScriptWorkflowAdapter(sandbox, root, enabledProperties());
        StepResult result = adapter.execute(script("echo ok"), context(), execution());
        assertEquals(StepResult.State.FAILED, result.state());
        assertTrue(result.errorMessage().contains("exitCode=2"));
    }

    @Test
    void disabledSandboxFailsClosedInsteadOfUsingHostShell() {
        ScriptWorkflowAdapter adapter = new ScriptWorkflowAdapter(request -> {
            throw new AssertionError("must not execute");
        }, root, new SandboxProperties());
        assertThrows(IllegalStateException.class, () -> adapter.execute(script("echo ok"), context(), execution()));
    }

    @Test
    void scriptPassesRunScopedDirectoryAndMapsTimeout() {
        AtomicReference<SandboxExecRequest> captured = new AtomicReference<>();
        ScriptWorkflowAdapter adapter = new ScriptWorkflowAdapter(request -> {
            captured.set(request);
            return new SandboxExecResult(-1, "", "timeout", true);
        }, root, enabledProperties());
        StepResult result = adapter.execute(script("echo ok"), context(), execution());
        assertTrue(result.errorMessage().contains("timed out after 60s"));
        assertEquals("echo ok", captured.get().command());
        assertEquals(root.resolve("99").resolve("1").toAbsolutePath().normalize(),
                captured.get().workingDirectory().toAbsolutePath().normalize());
        assertEquals(60, captured.get().timeoutSeconds());
    }

    @Test
    void scriptCreatesIsolatedWorkspaceAndReturnsStdout() {
        AtomicReference<SandboxExecRequest> captured = new AtomicReference<>();
        ScriptWorkflowAdapter adapter = new ScriptWorkflowAdapter(request -> {
            captured.set(request);
            return new SandboxExecResult(0, "ok", "", false);
        }, root, enabledProperties());
        StepResult result = adapter.execute(script("echo ok"), context(), execution());
        assertEquals(StepResult.State.SUCCEEDED, result.state());
        assertEquals("ok", result.outputValue());
        assertTrue(Files.isDirectory(captured.get().workingDirectory()));
        assertEquals(1_073_741_824L, captured.get().memoryBytes());
        assertEquals(100_000L, captured.get().cpuQuota());
        assertEquals(256, captured.get().pidsLimit());

        WorkflowRunContext other = new WorkflowRunContext(2L, 100L, 2L, 3L, Map.of());
        adapter.execute(script("echo other"), other, execution());
        assertNotEquals(captured.get().workingDirectory(), root.resolve("99").resolve("1"));
        assertTrue(Files.isDirectory(root.resolve("100").resolve("2")));
    }

    @Test
    void scriptRejectsWorkspaceSymlinkEscapeBeforeCreatingRunDirectory() throws IOException {
        Path outside = Files.createTempDirectory(root.getParent(), root.getFileName() + "-outside-");
        try {
            Path link = root.resolve("99");
            try {
                Files.createSymbolicLink(link, outside);
            } catch (IOException | UnsupportedOperationException | SecurityException e) {
                if (!System.getProperty("os.name").startsWith("Windows")) {
                    assumeTrue(false, "symbolic links unavailable: " + e);
                }
                try {
                    Process junction = new ProcessBuilder("cmd", "/c", "mklink", "/J",
                            link.toString(), outside.toString()).inheritIO().start();
                    assumeTrue(junction.waitFor() == 0, "directory junction unavailable");
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    assumeTrue(false, "directory junction interrupted");
                }
            }
            SandboxService sandbox = mock(SandboxService.class);
            ScriptWorkflowAdapter adapter = new ScriptWorkflowAdapter(sandbox, root, enabledProperties());
            assertThrows(IllegalStateException.class, () -> adapter.execute(script("echo ok"), context(), execution()));
            verifyNoInteractions(sandbox);
            assertFalse(Files.exists(outside.resolve("1")));
        } finally {
            Files.deleteIfExists(outside.resolve("1"));
            Files.deleteIfExists(root.resolve("99"));
            Files.deleteIfExists(outside);
        }
    }

    @Test
    void scriptHonorsJsonDeclarationAndCapsTimeout() {
        AtomicReference<SandboxExecRequest> captured = new AtomicReference<>();
        ScriptWorkflowAdapter adapter = new ScriptWorkflowAdapter(request -> {
            captured.set(request);
            return new SandboxExecResult(0, "{\"ok\":true}", "", false);
        }, new RunWorkspaceService(root.toString(), true), enabledProperties(), 120, new ObjectMapper());
        WorkflowStep jsonStep = new WorkflowStep("s", null, null, null, new StepMode.Script("echo json"),
                999, null, "out", "json", null, null, null, null, NodeKind.SCRIPT, null);
        StepResult result = adapter.execute(jsonStep, context(), execution());
        assertEquals(Map.of("ok", true), result.outputValue());
        assertEquals(120, captured.get().timeoutSeconds());

        StepResult invalid = new ScriptWorkflowAdapter(request -> new SandboxExecResult(0, "not-json", "", false),
                new RunWorkspaceService(root.toString(), true), enabledProperties(), 120,
                new ObjectMapper()).execute(jsonStep, context(), execution());
        assertEquals(StepResult.State.FAILED, invalid.state());
    }

    @Test
    void disabledSandboxDoesNotInstantiateScriptAdapter() {
        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(SandboxAutoConfiguration.class))
                .withUserConfiguration(ScriptWorkflowAdapter.class, DagNodeAdapterRegistry.class)
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).doesNotHaveBean(ScriptWorkflowAdapter.class);
                });
    }

    @Test
    void approvalReusesLegacyAdapterAndPauseToken() {
        StepAdapter legacy = mock(StepAdapter.class);
        StepResult paused = StepResult.paused("pause-token", "waiting");
        when(legacy.execute(any(), any())).thenReturn(paused);
        ApprovalWorkflowAdapter adapter = new ApprovalWorkflowAdapter(legacy);
        WorkflowStep step = new WorkflowStep("approval", null, null, null,
                new StepMode.Approval("manual", List.of("web"), "review", 30),
                null, null, null, null, null, null, null, null, NodeKind.APPROVAL, null);
        assertSame(paused, adapter.execute(step, context(), execution()));
        ArgumentCaptor<WorkflowStep> captor = ArgumentCaptor.forClass(WorkflowStep.class);
        verify(legacy).execute(captor.capture(), any());
        assertInstanceOf(StepMode.AwaitApproval.class, captor.getValue().mode());
        assertEquals("pause-token", paused.pauseToken());
    }

    @Test
    void sopUsesWorkspaceAndFailuresBecomeFailedResults() {
        AtomicReference<List<Object>> call = new AtomicReference<>();
        SopWorkflowPort port = (code, workspace, inputs, context) -> {
            call.set(List.of(code, workspace, inputs, context.runId()));
            return new NodeOutput("text", "sop-ok", "ok");
        };
        SopWorkflowAdapter adapter = new SopWorkflowAdapter(port);
        WorkflowStep step = new WorkflowStep("sop", null, null, null, new StepMode.Sop("daily"),
                null, null, null, null, null, null, null, null, NodeKind.SOP, null);
        StepResult result = adapter.execute(step, context(), execution());
        assertEquals("sop-ok", result.outputValue());
        assertEquals(List.of("daily", 99L, Map.of(), 1L), call.get());

        SopWorkflowAdapter failing = new SopWorkflowAdapter((code, workspace, inputs, context) -> {
            throw new IllegalArgumentException("SOP not found: " + code);
        });
        assertEquals(StepResult.State.FAILED, failing.execute(step, context(), execution()).state());
    }

    @Test
    void outputCodecAcceptsTextAndJsonOnly() {
        NodeOutput text = NodeOutputCodec.from(StepResult.succeeded("uri", "text", "ok", "ok"));
        assertEquals("ok", NodeOutputCodec.toStepResult(text, "uri").outputValue());
        NodeOutput json = NodeOutputCodec.from(StepResult.succeeded("uri", "json", Map.of("ok", true), "ok"));
        assertEquals(Map.of("ok", true), NodeOutputCodec.toStepResult(json, "uri").outputValue());
        assertThrows(IllegalArgumentException.class,
                () -> NodeOutputCodec.from(StepResult.succeeded("uri", "binary", new byte[]{1}, "bad")));
    }

    private SandboxProperties enabledProperties() {
        SandboxProperties properties = new SandboxProperties();
        properties.setEnabled(true);
        return properties;
    }

    private WorkflowStep script(String command) {
        return new WorkflowStep("s", null, null, null, new StepMode.Script(command),
                null, null, "out", "text", null, null, null, null, NodeKind.SCRIPT, null);
    }

    private WorkflowRunContext context() {
        return new WorkflowRunContext(1L, 99L, 2L, 3L, Map.of());
    }

    private DagExecution execution() {
        return new DagExecution(new WorkflowLease(1L, 99L, "o", 1, Instant.now().plusSeconds(30)), 1, 0, "k");
    }
}
