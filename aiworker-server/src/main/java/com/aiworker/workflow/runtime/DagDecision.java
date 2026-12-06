package com.aiworker.workflow.runtime;

import java.util.List;
import java.util.Map;
import java.util.Set;

public record DagDecision(List<String> ready, Set<String> skipped, boolean runSucceeded,
                          Map<String, Set<String>> selectedSuccessors) {
    public DagDecision(List<String> ready, Set<String> skipped, boolean runSucceeded) {
        this(ready, skipped, runSucceeded, Map.of());
    }

    public DagDecision {
        ready = ready == null ? List.of() : List.copyOf(ready);
        skipped = skipped == null ? Set.of() : Set.copyOf(skipped);
        selectedSuccessors = selectedSuccessors == null ? Map.of() : Map.copyOf(selectedSuccessors);
    }
}
