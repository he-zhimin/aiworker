package com.aiworker.sandbox;

import java.nio.file.Path;

public record SandboxExecRequest(String command, Path workingDirectory, int timeoutSeconds,
                                 long memoryBytes, long cpuQuota, int pidsLimit) {
}
