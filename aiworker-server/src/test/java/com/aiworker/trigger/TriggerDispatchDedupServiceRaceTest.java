package com.aiworker.trigger;

import com.aiworker.trigger.ingest.TriggerDispatchDedupService;
import com.aiworker.trigger.model.WorkflowTriggerDispatchEntity;
import com.aiworker.trigger.repository.WorkflowTriggerDispatchMapper;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DuplicateKeyException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class TriggerDispatchDedupServiceRaceTest {

    @Test
    void duplicateInsertWithoutVisibleRowRetriesTheInsert() {
        WorkflowTriggerDispatchMapper mapper = mock(WorkflowTriggerDispatchMapper.class);
        doThrow(new DuplicateKeyException("raced release"))
                .doReturn(1).when(mapper).insert(any(WorkflowTriggerDispatchEntity.class));
        when(mapper.selectOne(any())).thenReturn(null);
        TriggerDispatchDedupService service = new TriggerDispatchDedupService(mapper);

        assertEquals(TriggerDispatchDedupService.DispatchClaim.NEW, service.claim("race-evt", 99L, 7L));
    }
}
