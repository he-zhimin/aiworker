package com.aiworker.sandbox;

public record SandboxExecResult(int exitCode, String stdout, String stderr, boolean timedOut) {
}
