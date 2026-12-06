package com.aiworker.sandbox;

import com.github.dockerjava.api.DockerClient;
import com.github.dockerjava.core.DefaultDockerClientConfig;
import com.github.dockerjava.core.DockerClientConfig;
import com.github.dockerjava.core.DockerClientImpl;
import com.github.dockerjava.httpclient5.ApacheDockerHttpClient;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DockerSandboxIntegrationTest {
    @TempDir Path workspace;

    @Test
    void executesWritesAndTimesOutInsideRealDocker() throws Exception {
        DockerClientConfig config = DefaultDockerClientConfig.createDefaultConfigBuilder().build();
        ApacheDockerHttpClient httpClient = new ApacheDockerHttpClient.Builder()
                .dockerHost(config.getDockerHost())
                .sslConfig(config.getSSLConfig())
                .connectionTimeout(Duration.ofSeconds(5))
                .responseTimeout(Duration.ofSeconds(30))
                .build();
        DockerClient docker = DockerClientImpl.getInstance(config, httpClient);
        try {
            Assumptions.assumeTrue(probe(docker), "Docker unavailable");
            SandboxProperties properties = new SandboxProperties();
            properties.setUser("auto");
            properties.setDiskQuotaBytes(4096);
            DockerSandboxService service = new DockerSandboxService(docker, properties);

            SandboxExecResult ok = service.execute(new SandboxExecRequest(
                    "printf ok > result.txt && printf done", workspace, 10,
                    256L * 1024 * 1024, 50_000, 128));
            assertEquals(0, ok.exitCode());
            assertEquals("done", ok.stdout().trim());
            assertEquals("ok", Files.readString(workspace.resolve("result.txt")));

            IllegalStateException quota = assertThrows(IllegalStateException.class, () -> service.execute(
                    new SandboxExecRequest("dd if=/dev/zero of=large.bin bs=8192 count=1",
                            workspace, 10, 256L * 1024 * 1024, 50_000, 128)));
            assertTrue(quota.getMessage().contains("quota exceeded"));
            Files.delete(workspace.resolve("large.bin"));

            SandboxExecResult timeout = service.execute(new SandboxExecRequest(
                    "sleep 10", workspace, 1, 256L * 1024 * 1024, 50_000, 128));
            assertTrue(timeout.timedOut());
            assertEquals(-1, timeout.exitCode());
            assertFalse(hasSandboxContainers(docker));
        } finally {
            docker.close();
        }
    }

    private static boolean probe(DockerClient docker) {
        try {
            docker.pingCmd().exec();
            return true;
        } catch (RuntimeException e) {
            return false;
        }
    }

    private static boolean hasSandboxContainers(DockerClient docker) {
        try {
            return !docker.listContainersCmd()
                    .withLabelFilter(Map.of("aiworker.sandbox", "true"))
                    .exec().isEmpty();
        } catch (RuntimeException e) {
            return true;
        }
    }
}
