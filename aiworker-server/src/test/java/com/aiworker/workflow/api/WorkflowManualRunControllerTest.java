package com.aiworker.workflow.api;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.test.context.TestPropertySource;
import com.aiworker.aiworkerApplication;
import com.aiworker.common.result.R;
import com.aiworker.exception.aiworkerException;
import com.aiworker.trigger.dispatch.WorkflowGraphLoader;
import com.aiworker.workflow.compiler.WorkflowParser;
import com.aiworker.workflow.compiler.ir.WorkflowGraph;
import com.aiworker.workflow.model.WorkflowEntity;
import com.aiworker.workflow.model.WorkflowRunEntity;
import com.aiworker.workflow.repository.WorkflowMapper;
import com.aiworker.workflow.repository.WorkflowRunMapper;
import com.aiworker.workflow.runtime.StubAgentInvoker;
import com.aiworker.workflow.runtime.WorkflowRunResult;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Manual "run now" endpoint: a published, enabled workflow can be started
 * from the workflow page without planting a trigger row. The run must reuse
 * the same published-revision loader as the trigger path, honour workspace
 * isolation, and reject disabled / unpublished workflows with an actionable
 * message.
 */
@SpringBootTest(
        classes = aiworkerApplication.class,
        webEnvironment = SpringBootTest.WebEnvironment.NONE
)
@TestPropertySource(properties = {
        "spring.datasource.url=jdbc:h2:mem:workflow_manual_run_${random.uuid};MODE=MySQL;DATABASE_TO_LOWER=TRUE;CASE_INSENSITIVE_IDENTIFIERS=TRUE;DB_CLOSE_DELAY=-1",
        "spring.ai.dashscope.api-key=test-key",
        "spring.main.web-application-type=none",
        "aiworker.workflow.trigger.async-dispatch=false"
})
@Import({com.aiworker.workflow.runtime.StubAgentInvokerConfig.class,
        WorkflowManualRunControllerTest.StubGraphLoaderConfig.class})
class WorkflowManualRunControllerTest {

    private static final long WORKSPACE = 99L;

    @Autowired private WorkflowController controller;
    @Autowired private WorkflowMapper workflowMapper;
    @Autowired private WorkflowRunMapper runMapper;
    @Autowired private StubAgentInvoker stubInvoker;
    @Autowired private StubGraphLoader stubGraphLoader;

    @Test
    @DisplayName("run() executes the latest published revision and records a manual run.")
    void runNowExecutesPublishedRevision() {
        stubInvoker.reset();
        stubInvoker.respond("greeter", "hello world");
        stubGraphLoader.reset();
        long workflowId = createWorkflow("manual-run-ok", true, 11L);
        stubGraphLoader.bind(workflowId, 11L,
                "{\"steps\":[{\"name\":\"a\",\"agentName\":\"greeter\","
                        + "\"mode\":{\"type\":\"sequential\"},\"promptTemplate\":\"hi {{ inputs.who }}\"}]}");

        R<WorkflowRunResult> response = controller.runNow(workflowId,
                new WorkflowController.ManualRunRequest(Map.of("who", "alice")), 42L, WORKSPACE);

        assertEquals(200, response.getCode());
        assertNotNull(response.getData());
        assertEquals("succeeded", response.getData().state());
        assertEquals("hi alice", stubInvoker.lastPromptFor("greeter"));

        WorkflowRunEntity run = runMapper.selectById(response.getData().runId());
        assertNotNull(run);
        assertEquals(workflowId, run.getWorkflowId());
        assertEquals(11L, run.getRevisionId());
        assertEquals("manual:42", run.getTriggeredBy());
    }

    @Test
    @DisplayName("run() rejects an unpublished workflow with the workflow id in the message.")
    void runNowRejectsUnpublishedWorkflow() {
        long workflowId = createWorkflow("manual-run-unpublished", true, null);

        aiworkerException ex = assertThrows(aiworkerException.class,
                () -> controller.runNow(workflowId, null, 42L, WORKSPACE));

        assertEquals(400, ex.getCode());
        assertTrue(ex.getMessage().contains("workflowId=" + workflowId));
    }

    @Test
    @DisplayName("run() rejects a disabled workflow.")
    void runNowRejectsDisabledWorkflow() {
        long workflowId = createWorkflow("manual-run-disabled", false, 11L);

        aiworkerException ex = assertThrows(aiworkerException.class,
                () -> controller.runNow(workflowId, null, 42L, WORKSPACE));

        assertEquals(409, ex.getCode());
        assertTrue(ex.getMessage().contains("workflowId=" + workflowId));
    }

    @Test
    @DisplayName("run() treats a workflow from another workspace as not found.")
    void runNowRejectsCrossWorkspaceWorkflow() {
        long workflowId = createWorkflow("manual-run-cross-ws", true, 11L);

        aiworkerException ex = assertThrows(aiworkerException.class,
                () -> controller.runNow(workflowId, null, 42L, 100L));

        assertEquals(404, ex.getCode());
        assertTrue(ex.getMessage().contains("workflowId=" + workflowId));
    }

    @Test
    @DisplayName("run() reports a published revision that cannot be executed.")
    void runNowReportsUnloadableRevision() {
        stubGraphLoader.reset();
        long workflowId = createWorkflow("manual-run-unloadable", true, 11L);

        aiworkerException ex = assertThrows(aiworkerException.class,
                () -> controller.runNow(workflowId, null, 42L, WORKSPACE));

        assertEquals(409, ex.getCode());
        assertTrue(ex.getMessage().contains("workflowId=" + workflowId));
    }

    private long createWorkflow(String name, boolean enabled, Long latestRevisionId) {
        WorkflowEntity wf = new WorkflowEntity();
        wf.setWorkspaceId(WORKSPACE);
        wf.setName(name);
        wf.setEnabled(enabled);
        wf.setLatestRevisionId(latestRevisionId);
        workflowMapper.insert(wf);
        return wf.getId();
    }

    @TestConfiguration
    static class StubGraphLoaderConfig {
        @Bean
        @Primary
        StubGraphLoader stubGraphLoader(WorkflowParser parser) {
            return new StubGraphLoader(parser);
        }
    }

    static class StubGraphLoader implements WorkflowGraphLoader {
        private final WorkflowParser parser;
        private final Map<Long, Loaded> graphs = new ConcurrentHashMap<>();

        StubGraphLoader(WorkflowParser parser) { this.parser = parser; }

        void reset() { graphs.clear(); }

        void bind(long workflowId, long revisionId, String json) {
            WorkflowGraph graph = parser.parse(json);
            graphs.put(workflowId, new Loaded(graph, revisionId));
        }

        @Override
        public Loaded load(long workflowId) {
            return graphs.getOrDefault(workflowId, Loaded.missing());
        }
    }
}
