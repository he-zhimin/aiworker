package com.aiworker.workflow.quality;

import java.nio.file.Path;

/** Runs a quality-gate shell command inside the run workspace. */
public interface GateCommandExecutor {

    GateCommandResult run(Path workspace, String command, int timeoutSecs);
}
