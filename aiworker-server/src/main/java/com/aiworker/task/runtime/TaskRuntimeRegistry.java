package com.aiworker.task.runtime;

import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Registry of {@link TaskRuntime} adapters keyed by {@link TaskRuntime#sourceType()}.
 *
 * <p>This is the single entry point for "give me the unified graph for source X".
 * Callers (API, future board adapters) never branch on the concrete storage.
 */
@Component
public class TaskRuntimeRegistry {

    private final Map<String, TaskRuntime> runtimes = new LinkedHashMap<>();

    public TaskRuntimeRegistry(List<TaskRuntime> discovered) {
        for (TaskRuntime runtime : discovered) {
            runtimes.put(runtime.sourceType(), runtime);
        }
    }

    /** Source keys currently supported, in registration order. */
    public List<String> supportedSources() {
        return List.copyOf(runtimes.keySet());
    }

    /**
     * Load the unified graph for {@code sourceType}/{@code ownerId}.
     *
     * @throws IllegalArgumentException when the source is unknown or the owner
     *                                  does not exist
     */
    public TaskGraphView snapshot(String sourceType, Long ownerId) {
        TaskRuntime runtime = sourceType == null ? null : runtimes.get(sourceType);
        if (runtime == null) {
            throw new IllegalArgumentException("unknown task source: " + sourceType
                    + " (supported: " + runtimes.keySet() + ")");
        }
        return runtime.load(ownerId);
    }
}