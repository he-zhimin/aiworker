package com.aiworker.sandbox;

import com.github.dockerjava.api.DockerClient;
import com.github.dockerjava.api.command.CreateContainerCmd;
import com.github.dockerjava.api.command.CreateContainerResponse;
import com.github.dockerjava.api.command.ExecCreateCmd;
import com.github.dockerjava.api.command.ExecCreateCmdResponse;
import com.github.dockerjava.api.command.ExecStartCmd;
import com.github.dockerjava.api.command.InspectExecCmd;
import com.github.dockerjava.api.command.InspectExecResponse;
import com.github.dockerjava.api.command.RemoveContainerCmd;
import com.github.dockerjava.api.command.StartContainerCmd;
import com.github.dockerjava.api.model.AccessMode;
import com.github.dockerjava.api.model.Bind;
import com.github.dockerjava.api.model.Capability;
import com.github.dockerjava.api.model.Frame;
import com.github.dockerjava.api.model.HostConfig;
import com.github.dockerjava.api.model.StreamType;
import com.github.dockerjava.api.model.Volume;
import com.github.dockerjava.core.command.ExecStartResultCallback;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.RETURNS_SELF;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class DockerSandboxServiceTest {

    @TempDir Path workspace;
    private DockerClient docker;
    private CreateContainerCmd createContainer;
    private ExecCreateCmd execCreate;
    private ExecStartCmd execStart;
    private RemoveContainerCmd removeContainer;
    private InspectExecResponse inspected;
    private DockerSandboxService service;

    @BeforeEach
    void setUp() throws Exception {
        docker = mock(DockerClient.class);
        createContainer = mock(CreateContainerCmd.class, RETURNS_SELF);
        execCreate = mock(ExecCreateCmd.class, RETURNS_SELF);
        execStart = mock(ExecStartCmd.class);
        removeContainer = mock(RemoveContainerCmd.class, RETURNS_SELF);
        CreateContainerResponse created = mock(CreateContainerResponse.class);
        ExecCreateCmdResponse exec = mock(ExecCreateCmdResponse.class);
        inspected = mock(InspectExecResponse.class);
        when(inspected.getExitCode()).thenReturn(0);
        when(created.getId()).thenReturn("container-1");
        when(exec.getId()).thenReturn("exec-1");
        when(docker.createContainerCmd("aiworker-sandbox:21")).thenReturn(createContainer);
        when(createContainer.exec()).thenReturn(created);
        when(docker.startContainerCmd("container-1")).thenReturn(mock(StartContainerCmd.class));
        when(docker.execCreateCmd("container-1")).thenReturn(execCreate);
        when(execCreate.exec()).thenReturn(exec);
        when(docker.execStartCmd("exec-1")).thenReturn(execStart);
        when(docker.inspectExecCmd("exec-1")).thenReturn(mock(InspectExecCmd.class));
        when(docker.inspectExecCmd("exec-1").exec()).thenReturn(inspected);
        when(docker.removeContainerCmd("container-1")).thenReturn(removeContainer);
        doAnswer(invocation -> {
            invocation.<ExecStartResultCallback>getArgument(0).onNext(
                    new Frame(StreamType.STDOUT, "hello".getBytes(StandardCharsets.UTF_8)));
            invocation.<ExecStartResultCallback>getArgument(0).onComplete();
            return null;
        }).when(execStart).exec(any(ExecStartResultCallback.class));
        SandboxProperties properties = new SandboxProperties();
        properties.setUser("10001:10001");
        service = new DockerSandboxService(docker, properties);
    }

    @Test
    void appliesIsolationAndMountsValidatedWorkspace() {
        SandboxExecResult result = service.execute(new SandboxExecRequest(
                "printf hello", workspace, 5, 512L * 1024 * 1024, 50_000, 128));

        assertEquals(0, result.exitCode());
        assertEquals("hello", result.stdout());
        ArgumentCaptor<HostConfig> host = ArgumentCaptor.forClass(HostConfig.class);
        verify(createContainer).withHostConfig(host.capture());
        assertTrue(host.getValue().getReadonlyRootfs());
        assertTrue(List.of(host.getValue().getCapDrop()).contains(Capability.ALL));
        assertEquals("none", host.getValue().getNetworkMode());
        assertEquals(512L * 1024 * 1024, host.getValue().getMemory());
        assertEquals(1_073_741_824L, host.getValue().getDiskQuota());
        assertEquals(100_000L, host.getValue().getCpuPeriod());
        assertEquals(50_000L, host.getValue().getCpuQuota());
        assertEquals(128L, host.getValue().getPidsLimit());
        assertEquals("rw,noexec,nosuid,size=64m", host.getValue().getTmpFs().get("/tmp"));
        assertTrue(host.getValue().getSecurityOpts().contains("no-new-privileges:true"));
        Bind bind = host.getValue().getBinds()[0];
        assertEquals(workspace.toString(), bind.getPath());
        assertEquals("/workspace", bind.getVolume().getPath());
        assertEquals(AccessMode.rw, bind.getAccessMode());
        verify(createContainer).withUser("10001:10001");
        verify(createContainer).withLabels(argThat(labels ->
                "true".equals(labels.get("aiworker.sandbox"))
                        && labels.get("aiworker.exec.id") != null));
        verify(execCreate).withCmd("/bin/sh", "-c", "printf hello");
        verify(execCreate).withAttachStdout(true);
        verify(execCreate).withAttachStderr(true);
        verify(docker.inspectExecCmd("exec-1")).exec();
        verify(removeContainer).withForce(true);
        verify(removeContainer).exec();
    }

    @Test
    void timeoutDestroysContainerAndReportsTimedOut() {
        doAnswer(invocation -> null).when(execStart).exec(any(ExecStartResultCallback.class));

        SandboxExecResult result = service.execute(new SandboxExecRequest(
                "sleep 10", workspace, 1, 1024, 1000, 10));

        assertTrue(result.timedOut());
        assertEquals(-1, result.exitCode());
        verify(removeContainer).withForce(true);
        verify(removeContainer).exec();
    }

    @Test
    void rejectsWorkspaceAlreadyOverQuotaBeforeCreatingContainer() throws Exception {
        Files.write(workspace.resolve("large.bin"), new byte[11]);
        SandboxProperties properties = new SandboxProperties();
        properties.setUser("10001:10001");
        properties.setDiskQuotaBytes(10);
        service = new DockerSandboxService(docker, properties);

        IllegalStateException error = assertThrows(IllegalStateException.class, () -> service.execute(
                new SandboxExecRequest("printf hello", workspace, 1, 1024, 1000, 10)));

        assertTrue(error.getMessage().contains("actual=11"));
        assertTrue(error.getMessage().contains("limit=10"));
        verify(docker, never()).createContainerCmd(any(String.class));
    }

    @Test
    void stopsContainerWhenCommandExceedsWorkspaceQuota() throws Exception {
        SandboxProperties properties = new SandboxProperties();
        properties.setUser("10001:10001");
        properties.setDiskQuotaBytes(1024);
        service = new DockerSandboxService(docker, properties);
        CountDownLatch removed = new CountDownLatch(1);
        doAnswer(invocation -> {
            Files.write(workspace.resolve("large.bin"), new byte[2048]);
            removed.await(3, TimeUnit.SECONDS);
            invocation.<ExecStartResultCallback>getArgument(0).onComplete();
            return null;
        }).when(execStart).exec(any(ExecStartResultCallback.class));
        doAnswer(invocation -> {
            removed.countDown();
            return null;
        }).when(removeContainer).exec();

        IllegalStateException error = assertThrows(IllegalStateException.class, () -> service.execute(
                new SandboxExecRequest("dd if=/dev/zero of=large.bin bs=2048 count=1",
                        workspace, 5, 1024, 1000, 10)));

        assertTrue(error.getMessage().contains("quota exceeded"));
        assertTrue(error.getMessage().contains("workspace=" + workspace.toAbsolutePath()));
        assertEquals(0, removed.getCount());
    }

    @Test
    void checksQuotaAfterInspectingExitCode() throws Exception {
        SandboxProperties properties = new SandboxProperties();
        properties.setUser("10001:10001");
        properties.setDiskQuotaBytes(1024);
        service = new DockerSandboxService(docker, properties);
        InspectExecCmd inspect = mock(InspectExecCmd.class);
        when(docker.inspectExecCmd("exec-1")).thenReturn(inspect);
        doAnswer(invocation -> {
            Files.write(workspace.resolve("late-large.bin"), new byte[2048]);
            return inspected;
        }).when(inspect).exec();

        IllegalStateException error = assertThrows(IllegalStateException.class, () -> service.execute(
                new SandboxExecRequest("dd if=/dev/zero of=late-large.bin bs=2048 count=1",
                        workspace, 5, 1024, 1000, 10)));

        assertTrue(error.getMessage().contains("quota exceeded"));
        assertTrue(error.getMessage().contains("actual=2048"));
        verify(removeContainer, atLeastOnce()).withForce(true);
    }

    @Test
    void cleanupFailureIsNotReportedAsSuccessfulTermination() {
        doThrow(new IllegalStateException("daemon unavailable"))
                .when(removeContainer).exec();

        IllegalStateException error = assertThrows(IllegalStateException.class, () -> service.execute(
                new SandboxExecRequest("printf hello", workspace, 1, 1024, 1000, 10)));

        assertTrue(error.getMessage().contains("container-1"));
    }

    @Test
    void cleanupFailureDoesNotReplaceExecutionFailure() {
        IllegalStateException executionFailure = new IllegalStateException("exec start failed");
        IllegalStateException cleanupFailure = new IllegalStateException("cleanup failed");
        doThrow(executionFailure).when(execStart).exec(any(ExecStartResultCallback.class));
        doThrow(cleanupFailure).when(removeContainer).exec();

        IllegalStateException error = assertThrows(IllegalStateException.class, () -> service.execute(
                new SandboxExecRequest("printf hello", workspace, 1, 1024, 1000, 10)));

        assertSame(executionFailure, error);
        assertEquals(1, error.getSuppressed().length);
        assertSame(cleanupFailure, error.getSuppressed()[0]);
    }

    @Test
    void outputIsBounded() {
        SandboxProperties properties = new SandboxProperties();
        properties.setMaxOutputBytes(3);
        service = new DockerSandboxService(docker, properties);
        doAnswer(invocation -> {
            invocation.<ExecStartResultCallback>getArgument(0).onNext(
                    new Frame(StreamType.STDOUT, "abcdef".getBytes(StandardCharsets.UTF_8)));
            invocation.<ExecStartResultCallback>getArgument(0).onComplete();
            return null;
        }).when(execStart).exec(any(ExecStartResultCallback.class));

        SandboxExecResult result = service.execute(new SandboxExecRequest(
                "printf abcdef", workspace, 1, 1024, 1000, 10));

        assertEquals("abc\n...[output truncated]", result.stdout());
    }
}
