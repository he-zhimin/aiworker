package com.aiworker.workflow.api;

import com.aiworker.audit.service.AuditEventService;
import com.aiworker.sandbox.SandboxExecRequest;
import com.aiworker.sandbox.SandboxExecResult;
import com.aiworker.sandbox.SandboxProperties;
import com.aiworker.sandbox.SandboxService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.ObjectProvider;

import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.MessageDigest;
import java.util.HexFormat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class RunTerminalServiceTest {

    private SandboxService sandbox;
    private AuditEventService audit;
    private SandboxProperties properties;
    private Path runDir;

    @BeforeEach
    void setUp() {
        sandbox = mock(SandboxService.class);
        audit = mock(AuditEventService.class);
        properties = new SandboxProperties();
        properties.setEnabled(true);
        properties.setMemoryBytes(1024);
        properties.setCpuQuota(2048);
        properties.setPidsLimit(32);
        runDir = Paths.get("target", "run-terminal-test");
    }

    @Test
    void failsClosedWhenSandboxBeanMissing() {
        RunTerminalService service = new RunTerminalService(provider(null), properties, audit);

        IllegalStateException error = assertThrows(IllegalStateException.class,
                () -> service.execute(9L, 3L, runDir, "echo hi", 10));

        assertTrue(error.getMessage().contains("sandbox"), error.getMessage());
        assertTrue(error.getMessage().contains("9"), error.getMessage());
        verifyNoInteractions(audit);
    }

    @Test
    void executesInSandboxWithCappedTimeoutAndHashedAudit() throws Exception {
        when(sandbox.execute(any())).thenReturn(new SandboxExecResult(0, "hi\n", "", false));
        RunTerminalService service = new RunTerminalService(provider(sandbox), properties, audit);

        RunTerminalService.TerminalResult result = service.execute(9L, 3L, runDir, "echo hi", 500);

        assertFalse(result.timedOut());
        assertEquals("hi\n", result.stdout());
        ArgumentCaptor<SandboxExecRequest> request = ArgumentCaptor.forClass(SandboxExecRequest.class);
        verify(sandbox).execute(request.capture());
        assertEquals("echo hi", request.getValue().command());
        assertEquals(runDir, request.getValue().workingDirectory());
        assertEquals(120, request.getValue().timeoutSeconds());
        assertEquals(1024, request.getValue().memoryBytes());
        assertEquals(2048, request.getValue().cpuQuota());
        assertEquals(32, request.getValue().pidsLimit());

        String sha = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest("echo hi".getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        ArgumentCaptor<String> detail = ArgumentCaptor.forClass(String.class);
        verify(audit).recordSync(eq("workflow.run.terminal.exec"), eq("WORKFLOW_RUN"), eq("9"),
                any(), detail.capture());
        assertTrue(detail.getValue().contains(sha), detail.getValue());
        assertFalse(detail.getValue().contains("echo hi"), detail.getValue());
    }

    @Test
    void rejectsBlankCommand() {
        RunTerminalService service = new RunTerminalService(provider(sandbox), properties, audit);

        assertThrows(IllegalArgumentException.class, () -> service.execute(9L, 3L, runDir, "  ", 10));
        verifyNoInteractions(sandbox, audit);
    }

    private static ObjectProvider<SandboxService> provider(SandboxService service) {
        return new ObjectProvider<>() {
            @Override public SandboxService getObject(Object... args) { return service; }
            @Override public SandboxService getIfAvailable() { return service; }
            @Override public SandboxService getIfUnique() { return service; }
            @Override public SandboxService getObject() {
                if (service == null) throw new java.util.NoSuchElementException();
                return service;
            }
        };
    }
}
