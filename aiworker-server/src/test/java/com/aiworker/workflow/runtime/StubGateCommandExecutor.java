package com.aiworker.workflow.runtime;

import com.aiworker.workflow.quality.GateCommandExecutor;
import com.aiworker.workflow.quality.GateCommandResult;

import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Test gate executor: scripts a sequence of exit codes per command and
 * defaults to success. Sandbox execution is unavailable in unit tests, so
 * this stands in for {@code SandboxGateCommandExecutor}.
 */
public class StubGateCommandExecutor implements GateCommandExecutor {

    private final Map<String, Deque<Integer>> scripts = new ConcurrentHashMap<>();
    private final Map<String, AtomicInteger> invocations = new ConcurrentHashMap<>();
    private final Map<String, Path> lastWorkingDirs = new ConcurrentHashMap<>();

    public synchronized void reset() {
        scripts.clear();
        invocations.clear();
        lastWorkingDirs.clear();
    }

    public synchronized void failThenPass(String command) {
        scripts.computeIfAbsent(command, ignored -> new ArrayDeque<>()).addAll(java.util.List.of(1, 0));
    }

    public synchronized void alwaysFail(String command) {
        scripts.computeIfAbsent(command, ignored -> new ArrayDeque<>()).addAll(java.util.List.of(1, 1, 1));
    }

    public int invocationCount(String command) {
        AtomicInteger count = invocations.get(command);
        return count == null ? 0 : count.get();
    }

    public Path lastWorkingDir(String command) {
        return lastWorkingDirs.get(command);
    }

    @Override
    public GateCommandResult run(Path workspace, String command, int timeoutSecs) {
        invocations.computeIfAbsent(command, ignored -> new AtomicInteger()).incrementAndGet();
        lastWorkingDirs.put(command, workspace);
        Integer exit = scripts.getOrDefault(command, new ArrayDeque<>()).poll();
        return new GateCommandResult(exit == null ? 0 : exit, false, "stub", exit == null ? "" : "stubbed failure");
    }
}
