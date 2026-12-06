package com.aiworker.operations;

import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class OperationAuditTrailTest {

    @Test
    void masksSensitiveKeysAndKeepsBusinessIds() {
        String detail = new OperationAuditTrail().detail(
                new OperationCaller(9L, 42L, "alice", "user", "mcp-http", "127.0.0.1"),
                "requirement.delivery.sync",
                Map.of("requirementId", 7L, "apiToken", "secret-value"),
                "ok", null);
        assertTrue(detail.contains("\"requirementId\":\"7\""));
        assertTrue(detail.contains("\"apiToken\":\"***\""));
        assertFalse(detail.contains("secret-value"));
        assertTrue(detail.contains("\"channel\":\"mcp-http\""));
    }

    @Test
    void truncatesOversizedValues() {
        String huge = "x".repeat(500);
        String detail = new OperationAuditTrail().detail(
                new OperationCaller(9L, 42L, "alice", "user", "rest", null),
                "op.id", Map.of("note", huge), "ok", null);
        assertTrue(detail.length() < 1200);
        assertFalse(detail.contains(huge));
    }
}
