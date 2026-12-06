package com.aiworker.trigger;

import com.aiworker.aiworkerApplication;
import com.aiworker.trigger.ingest.TriggerDispatchDedupService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.TestPropertySource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

@SpringBootTest(classes = aiworkerApplication.class, webEnvironment = SpringBootTest.WebEnvironment.NONE)
@TestPropertySource(properties = {
        "spring.datasource.url=jdbc:h2:mem:trigger_dedup_${random.uuid};MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
        "spring.ai.dashscope.api-key=test-key",
        "spring.main.web-application-type=none",
        "aiworker.workflow.trigger.async-dispatch=false"
})
class TriggerDispatchDedupServiceTest {

    @Autowired TriggerDispatchDedupService service;

    @Test
    void duplicateClaimIsIdempotentAndReleaseAllowsRetry() {
        assertEquals(TriggerDispatchDedupService.DispatchClaim.NEW, service.claim("e1", 99L, 7L));
        assertEquals(TriggerDispatchDedupService.DispatchClaim.DUPLICATE, service.claim("e1", 99L, 7L));
        service.release("e1", 99L);
        assertEquals(TriggerDispatchDedupService.DispatchClaim.NEW, service.claim("e1", 99L, 7L));
        service.complete("e1", 99L);
        assertEquals(TriggerDispatchDedupService.DispatchClaim.DUPLICATE, service.claim("e1", 99L, 7L));
    }

    @Test
    void eventIdCannotBeReusedAcrossWorkspaceOrTrigger() {
        assertEquals(TriggerDispatchDedupService.DispatchClaim.NEW, service.claim("e2", 99L, 7L));
        assertThrows(IllegalStateException.class, () -> service.claim("e2", 100L, 7L));
        assertThrows(IllegalStateException.class, () -> service.claim("e2", 99L, 8L));
    }

    @Test
    void releaseAndCompleteAreWorkspaceScopedAndCannotRemoveSucceededClaim() {
        assertEquals(TriggerDispatchDedupService.DispatchClaim.NEW, service.claim("e3", 99L, 7L));
        service.release("e3", 100L);
        assertEquals(TriggerDispatchDedupService.DispatchClaim.DUPLICATE, service.claim("e3", 99L, 7L));
        service.complete("e3", 99L);
        service.release("e3", 99L);
        assertEquals(TriggerDispatchDedupService.DispatchClaim.DUPLICATE, service.claim("e3", 99L, 7L));
    }

    @Test
    void releasedClaimKeepsItsOwnerAndCannotBeClaimedByAnotherScope() {
        assertEquals(TriggerDispatchDedupService.DispatchClaim.NEW, service.claim("e4", 99L, 7L));
        service.release("e4", 99L);

        assertThrows(IllegalStateException.class, () -> service.claim("e4", 100L, 7L));
        assertThrows(IllegalStateException.class, () -> service.claim("e4", 99L, 8L));
        assertEquals(TriggerDispatchDedupService.DispatchClaim.NEW, service.claim("e4", 99L, 7L));
        assertEquals(TriggerDispatchDedupService.DispatchClaim.DUPLICATE, service.claim("e4", 99L, 7L));
    }
}
