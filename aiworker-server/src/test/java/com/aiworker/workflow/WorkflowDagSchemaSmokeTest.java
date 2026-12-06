package com.aiworker.workflow;

import com.aiworker.aiworkerApplication;
import com.aiworker.workflow.model.WorkflowDagAttemptEntity;
import com.aiworker.workflow.model.WorkflowRunEntity;
import com.aiworker.workflow.model.WorkflowRunEventEntity;
import com.aiworker.workflow.model.WorkflowRunPauseEntity;
import com.aiworker.workflow.model.WorkflowRunStepEntity;
import com.aiworker.workflow.repository.WorkflowDagAttemptMapper;
import com.aiworker.workflow.repository.WorkflowRunEventMapper;
import com.aiworker.workflow.repository.WorkflowRunMapper;
import com.aiworker.workflow.repository.WorkflowRunPauseMapper;
import com.aiworker.workflow.repository.WorkflowRunStepMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;

import java.time.Instant;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(classes = aiworkerApplication.class, webEnvironment = SpringBootTest.WebEnvironment.NONE)
@TestPropertySource(properties = {
        "spring.datasource.url=jdbc:h2:mem:dag_schema_${random.uuid};MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
        "spring.ai.dashscope.api-key=test-key", "spring.main.web-application-type=none"
})
class WorkflowDagSchemaSmokeTest {
    @Autowired JdbcTemplate jdbc;
    @Autowired WorkflowRunMapper runs;
    @Autowired WorkflowRunEventMapper events;
    @Autowired WorkflowDagAttemptMapper attempts;
    @Autowired WorkflowRunStepMapper steps;
    @Autowired WorkflowRunPauseMapper pauses;

    @Test
    void v203CreatesRuntimeColumnsAndUniqueIndexes() {
        assertEquals(1, jdbc.queryForObject("""
            SELECT COUNT(*) FROM information_schema.columns
            WHERE table_name='aiworker_workflow_run' AND column_name='snapshot_ref'
            """, Integer.class));
        assertEquals(1, jdbc.queryForObject("""
            SELECT COUNT(*) FROM information_schema.columns
            WHERE table_name='aiworker_workflow_run' AND column_name='lease_generation'
            """, Integer.class));
        assertEquals(1, jdbc.queryForObject("""
            SELECT COUNT(*) FROM information_schema.columns
            WHERE table_name='aiworker_workflow_run_step' AND column_name='rework_no'
            """, Integer.class));
        assertNotNull(events);
        assertNotNull(attempts);
        assertNotNull(runs);
    }

    @Test
    void eventAndAttemptRowsRoundTrip() {
        WorkflowRunEntity run = new WorkflowRunEntity();
        run.setWorkflowId(1L);
        run.setRevisionId(1L);
        run.setWorkspaceId(99L);
        run.setState("running");
        run.setRuntimeVersion("dag-v1");
        runs.insert(run);
        assertNotNull(run.getId());

        WorkflowRunEventEntity event = new WorkflowRunEventEntity();
        event.setRunId(run.getId());
        event.setWorkspaceId(99L);
        event.setEventSeq(1L);
        event.setEventId(UUID.randomUUID().toString());
        event.setEventType("run_started");
        event.setPayloadJson("{}");
        event.setCreatedAt(Instant.now());
        events.insert(event);
        assertNotNull(event.getId());
        assertEquals(1L, events.selectById(event.getId()).getEventSeq());
        WorkflowRunEventEntity duplicateSeq = new WorkflowRunEventEntity();
        duplicateSeq.setRunId(run.getId());
        duplicateSeq.setWorkspaceId(99L);
        duplicateSeq.setEventSeq(1L);
        duplicateSeq.setEventId(UUID.randomUUID().toString());
        duplicateSeq.setEventType("duplicate");
        duplicateSeq.setPayloadJson("{}");
        duplicateSeq.setCreatedAt(Instant.now());
        assertThrows(org.springframework.dao.DuplicateKeyException.class, () -> events.insert(duplicateSeq));

        WorkflowDagAttemptEntity attempt = new WorkflowDagAttemptEntity();
        attempt.setRunId(run.getId());
        attempt.setWorkspaceId(99L);
        attempt.setNodeName("a");
        attempt.setAttemptNo(1);
        attempt.setReworkNo(0);
        attempt.setDispatchKey(UUID.randomUUID().toString());
        attempt.setState("running");
        attempt.setGeneration(0L);
        attempt.setCreatedAt(Instant.now());
        attempts.insert(attempt);
        assertNotNull(attempt.getId());
        assertEquals("a", attempts.selectById(attempt.getId()).getNodeName());

        WorkflowRunStepEntity step = new WorkflowRunStepEntity();
        step.setRunId(run.getId());
        step.setStepIndex(0);
        step.setStepName("approval");
        step.setAttemptNo(1);
        step.setReworkNo(0);
        steps.insert(step);
        WorkflowRunPauseEntity firstPause = new WorkflowRunPauseEntity();
        firstPause.setRunId(run.getId());
        firstPause.setStepId(step.getId());
        firstPause.setPauseKind("await_approval");
        firstPause.setPauseToken("first-" + UUID.randomUUID());
        firstPause.setAttemptNo(1);
        firstPause.setReworkNo(0);
        firstPause.setPausedAt(java.time.LocalDateTime.now());
        pauses.insert(firstPause);
        WorkflowRunPauseEntity reworkPause = new WorkflowRunPauseEntity();
        reworkPause.setRunId(run.getId());
        reworkPause.setStepId(step.getId());
        reworkPause.setPauseKind("await_approval");
        reworkPause.setPauseToken("second-" + UUID.randomUUID());
        reworkPause.setAttemptNo(1);
        reworkPause.setReworkNo(1);
        reworkPause.setPausedAt(java.time.LocalDateTime.now());
        pauses.insert(reworkPause);
        assertEquals(2L, pauses.selectCount(new com.baomidou.mybatisplus.core.conditions.query.QueryWrapper<WorkflowRunPauseEntity>()
                .eq("run_id", run.getId()).eq("step_id", step.getId())));
    }
}
