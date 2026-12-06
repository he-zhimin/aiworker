package com.aiworker.trigger.ingest;

import com.aiworker.trigger.dispatch.TriggerDispatcher;
import com.aiworker.trigger.repository.TriggerEventMapper;
import com.aiworker.trigger.repository.TriggerMapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.mockito.Mockito.mock;

class TriggerPayloadDedupKeyTest {

    @Test
    void payloadKeyDoesNotDependOnMapInsertionOrder() {
        TriggerEventIngestService service = newService();

        Map<String, Object> xFirst = new LinkedHashMap<>();
        xFirst.put("x", 1);
        xFirst.put("y", 2);
        Map<String, Object> yFirst = new LinkedHashMap<>();
        yFirst.put("y", 2);
        yFirst.put("x", 1);

        Map<String, Object> ab = new LinkedHashMap<>();
        ab.put("alpha", 1);
        ab.put("nested", xFirst);
        Map<String, Object> ba = new LinkedHashMap<>();
        ba.put("nested", yFirst);
        ba.put("alpha", 1);

        assertEquals(service.payloadDedupKey(9L, 7L, ab), service.payloadDedupKey(9L, 7L, ba));
    }

    @Test
    void payloadKeyStaysScopedAndContentSensitive() {
        TriggerEventIngestService service = newService();
        Map<String, Object> payload = Map.of("alpha", 1);

        assertEquals(service.payloadDedupKey(9L, 7L, payload),
                service.payloadDedupKey(9L, 7L, Map.of("alpha", 1)));
        assertNotEquals(service.payloadDedupKey(9L, 7L, payload),
                service.payloadDedupKey(10L, 7L, payload));
        assertNotEquals(service.payloadDedupKey(9L, 7L, payload),
                service.payloadDedupKey(9L, 8L, payload));
        assertNotEquals(service.payloadDedupKey(9L, 7L, payload),
                service.payloadDedupKey(9L, 7L, Map.of("alpha", 2)));
    }

    private static TriggerEventIngestService newService() {
        return new TriggerEventIngestService(
                mock(TriggerMapper.class),
                mock(TriggerEventMapper.class),
                mock(TriggerDispatchDedupService.class),
                mock(TriggerDispatcher.class),
                mock(BotSelfFilter.class),
                new ObjectMapper(),
                mock(TriggerPatternMatcher.class));
    }
}
