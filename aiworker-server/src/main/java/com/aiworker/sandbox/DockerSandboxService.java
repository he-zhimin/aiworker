package com.aiworker.sandbox;

import com.github.dockerjava.api.DockerClient;
import com.github.dockerjava.api.command.CreateContainerCmd;
import com.github.dockerjava.api.command.ExecCreateCmd;
import com.github.dockerjava.api.command.InspectExecResponse;
import com.github.dockerjava.api.exception.NotFoundException;
import com.github.dockerjava.api.model.AccessMode;
import com.github.dockerjava.api.model.Bind;
import com.github.dockerjava.api.model.Capability;
import com.github.dockerjava.api.model.HostConfig;
import com.github.dockerjava.api.model.Volume;
import com.github.dockerjava.core.command.ExecStartResultCallback;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

public class DockerSandboxService implements SandboxService {

    private static final Logger log = LoggerFactory.getLogger(DockerSandboxService.class);

    private final DockerClient docker;
    private final SandboxProperties properties;
    private final SandboxUserResolver userResolver = new SandboxUserResolver();

    public DockerSandboxService(DockerClient docker, SandboxProperties properties) {
        this.docker = docker;
        this.properties = properties;
    }

    public void close() {
        try {
            docker.close();
        } catch (IOException e) {
            throw new IllegalStateException("Failed to close Docker client", e);
        }
    }

    @Override
    public SandboxExecResult execute(SandboxExecRequest request) {
        if (request.workingDirectory() == null || !Files.isDirectory(request.workingDirectory())) {
            throw new IllegalArgumentException("Sandbox workspace must be an existing directory");
        }
        if (request.timeoutSeconds() <= 0) {
            throw new IllegalArgumentException("Sandbox timeout must be positive");
        }
        try (WorkspaceQuotaMonitor preflight = new WorkspaceQuotaMonitor(
                request.workingDirectory(), properties.getDiskQuotaBytes(), () -> { })) {
            preflight.check();
            if (preflight.isExceeded()) {
                throw preflight.failure();
            }
        }

        String containerId = null;
        String execId = null;
        WorkspaceQuotaMonitor quotaMonitor = null;
        BoundedOutputStream stdout = new BoundedOutputStream(properties.getMaxOutputBytes());
        BoundedOutputStream stderr = new BoundedOutputStream(properties.getMaxOutputBytes());
        boolean timedOut = false;
        Throwable executionFailure = null;
        try {
            HostConfig hostConfig = HostConfig.newHostConfig()
                    .withMemory(request.memoryBytes())
                    .withDiskQuota(properties.getDiskQuotaBytes())
                    .withCpuPeriod(100_000L)
                    .withCpuQuota(request.cpuQuota())
                    .withPidsLimit((long) request.pidsLimit())
                    .withReadonlyRootfs(true)
                    .withCapDrop(Capability.ALL)
                    .withSecurityOpts(java.util.List.of("no-new-privileges:true"))
                    .withNetworkMode("none")
                    .withTmpFs(Map.of("/tmp", "rw,noexec,nosuid,size=64m"))
                    .withBinds(new Bind(request.workingDirectory().toAbsolutePath().normalize().toString(),
                            new Volume("/workspace"), AccessMode.rw));

            CreateContainerCmd create = docker.createContainerCmd(properties.getImage())
                    .withHostConfig(hostConfig)
                    .withUser(userResolver.resolve(request.workingDirectory(), properties.getUser()))
                    .withWorkingDir("/workspace")
                    .withCmd("sleep", "infinity")
                    .withLabels(Map.of("aiworker.sandbox", "true", "aiworker.exec.id", UUID.randomUUID().toString()));
            containerId = create.exec().getId();
            String runningContainerId = containerId;
            quotaMonitor = new WorkspaceQuotaMonitor(request.workingDirectory(),
                    properties.getDiskQuotaBytes(), () -> docker.removeContainerCmd(runningContainerId)
                            .withForce(true).exec());
            quotaMonitor.start();
            docker.startContainerCmd(containerId).exec();

            ExecCreateCmd execCreate = docker.execCreateCmd(containerId)
                    .withCmd("/bin/sh", "-c", request.command())
                    .withAttachStdout(true)
                    .withAttachStderr(true);
            execId = execCreate.exec().getId();

            try (ExecStartResultCallback callback = new ExecStartResultCallback(stdout, stderr)) {
                docker.execStartCmd(execId).exec(callback);
                timedOut = !callback.awaitCompletion(request.timeoutSeconds(), TimeUnit.SECONDS);
            } catch (IOException e) {
                throw new IllegalStateException("Failed to close sandbox output streams", e);
            }
            if (quotaMonitor.isExceeded()) {
                throw quotaMonitor.failure();
            }
            int exitCode = timedOut ? -1 : inspectExitCode(execId);
            quotaMonitor.check();
            if (quotaMonitor.isExceeded()) {
                throw quotaMonitor.failure();
            }
            return new SandboxExecResult(exitCode, output(stdout), output(stderr), timedOut);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            IllegalStateException interrupted = new IllegalStateException(
                    "Interrupted while waiting for sandbox command", e);
            executionFailure = interrupted;
            throw interrupted;
        } catch (RuntimeException | Error e) {
            executionFailure = e;
            if (quotaMonitor != null && quotaMonitor.isExceeded() && e != quotaMonitor.failure()) {
                quotaMonitor.failure().addSuppressed(e);
                log.warn("[Sandbox] Docker execution stopped after workspace quota violation");
                throw quotaMonitor.failure();
            }
            log.warn("[Sandbox] Docker execution failed: {}", e.getMessage());
            throw e;
        } finally {
            if (quotaMonitor != null) {
                quotaMonitor.close();
            }
            RuntimeException cleanupFailure = null;
            if (containerId != null) {
                try {
                    docker.removeContainerCmd(containerId).withForce(true).exec();
                } catch (RuntimeException e) {
                    if (!(e instanceof NotFoundException)) {
                        if (cleanupFailure != null) {
                            cleanupFailure.addSuppressed(e);
                        } else {
                            cleanupFailure = e;
                        }
                    }
                }
            }
            if (cleanupFailure != null) {
                log.error("[Sandbox] Cleanup failed; container {} may still be running", containerId, cleanupFailure);
                if (executionFailure != null) {
                    executionFailure.addSuppressed(cleanupFailure);
                } else {
                    throw new IllegalStateException("Sandbox cleanup failed; container " + containerId
                            + " may still be running", cleanupFailure);
                }
            }
        }
    }

    private int inspectExitCode(String execId) {
        InspectExecResponse state = docker.inspectExecCmd(execId).exec();
        Integer exitCode = state.getExitCode();
        return exitCode == null ? -1 : exitCode.intValue();
    }

    private static String output(BoundedOutputStream stream) {
        return stream.text(StandardCharsets.UTF_8) + (stream.truncated ? "\n...[output truncated]" : "");
    }

    private static final class BoundedOutputStream extends OutputStream {
        private final ByteArrayOutputStream delegate = new ByteArrayOutputStream();
        private final int maxBytes;
        private boolean truncated;

        private BoundedOutputStream(int maxBytes) {
            this.maxBytes = maxBytes;
        }

        @Override
        public synchronized void write(int value) throws IOException {
            if (delegate.size() < maxBytes) {
                delegate.write(value);
            } else {
                truncated = true;
            }
        }

        @Override
        public synchronized void write(byte[] bytes, int offset, int length) throws IOException {
            int remaining = maxBytes - delegate.size();
            if (remaining > 0) {
                delegate.write(bytes, offset, Math.min(length, remaining));
            }
            if (length > remaining) {
                truncated = true;
            }
        }

        private synchronized String text(java.nio.charset.Charset charset) {
            return delegate.toString(charset);
        }
    }
}
