package com.aiworker.workflow.runtime;

import com.aiworker.workflow.compiler.ir.NodeKind;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

@Component
public class DagNodeAdapterRegistry {

    private final Map<NodeKind, DagNodeAdapter> adapters;

    public DagNodeAdapterRegistry(List<DagNodeAdapter> adapters) {
        this.adapters = adapters.stream().collect(Collectors.toUnmodifiableMap(
                DagNodeAdapter::nodeKind, Function.identity()));
    }

    public DagNodeAdapter adapter(NodeKind kind) {
        DagNodeAdapter adapter = adapters.get(kind);
        if (adapter == null) {
            throw new IllegalArgumentException("no DAG adapter for " + kind);
        }
        return adapter;
    }
}
