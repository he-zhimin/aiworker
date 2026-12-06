package com.aiworker.workflow.quality;

/** Outcome of one gate command execution. */
public record GateCommandResult(int exitCode, boolean timedOut, String stdout, String stderr) {
}
