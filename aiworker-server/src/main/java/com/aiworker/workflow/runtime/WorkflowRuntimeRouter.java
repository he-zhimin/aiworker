package com.aiworker.workflow.runtime;

import com.aiworker.workflow.compiler.ir.WorkflowGraph;
import com.aiworker.workflow.model.WorkflowRunEntity;
import org.springframework.stereotype.Component;

@Component
public class WorkflowRuntimeRouter {

    public boolean shouldUseDag(WorkflowGraph graph, boolean enabled) {
        return enabled && "2.0".equals(graph.schemaVersion());
    }

    public boolean shouldUseDag(WorkflowRunEntity run) {
        return DagRunSnapshotService.RUNTIME_VERSION.equals(run.getRuntimeVersion());
    }
}
