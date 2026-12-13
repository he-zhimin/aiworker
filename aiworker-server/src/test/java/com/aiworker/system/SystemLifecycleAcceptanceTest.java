package com.aiworker.system;

import com.aiworker.aiworkerApplication;
import com.aiworker.auth.model.UserEntity;
import com.aiworker.auth.service.AuthService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.TestPropertySource;

import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Phase 10.3 acceptance: version/migration introspection over REST, admin-only
 * gating, lifecycle event recording with validation, newest-first listing and
 * schemaVersion derived from the applied Flyway ledger.
 */
@SpringBootTest(classes = aiworkerApplication.class,
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
                "spring.flyway.enabled=true",
                "spring.flyway.locations=classpath:db/migration/h2"
        })
@TestPropertySource(properties = {
        "spring.datasource.url=jdbc:h2:mem:p10_system_${random.uuid};MODE=MySQL;DATABASE_TO_LOWER=TRUE;CASE_INSENSITIVE_IDENTIFIERS=TRUE;DB_CLOSE_DELAY=-1",
        "spring.ai.dashscope.api-key=test-key",
        "aiworker.jwt.secret=phase10-system-secret-0123456789",
        "aiworker.feature-flag.refresh-ms=999999",
        "aiworker.workflow.dag-runtime.recovery-initial-delay-ms=3600000",
        "aiworker.notification.retention-initial-delay-ms=3600000",
        "aiworker.notification.retention-interval-ms=3600000"
})
class SystemLifecycleAcceptanceTest {

    @Autowired TestRestTemplate rest;
    @Autowired AuthService authService;

    private final ObjectMapper json = new ObjectMapper();
    private String adminToken;
    private String userToken;

    @BeforeEach
    void setUp() {
        UserEntity admin = authService.findByUsername("admin");
        assertNotNull(admin, "seeded admin user is required");
        adminToken = authService.generateToken(admin);

        UserEntity regular = new UserEntity();
        regular.setUsername("system-" + UUID.randomUUID().toString().substring(0, 8));
        regular.setPassword("Passw0rd!2345");
        regular.setRole("user");
        userToken = authService.generateToken(authService.createUser(regular));
    }

    /** Schema version follows migrations, so it must not be pinned in the test. */
    private String latestMigrationVersion() {
        JsonNode migrations = data(get("/api/v1/system/migrations", adminToken));
        assertTrue(migrations.size() > 0);
        return migrations.get(migrations.size() - 1).get("version").asText();
    }

    @Test
    void versionReflectsAppliedSchemaAndIsViewableByMembers() {
        JsonNode info = data(get("/api/v1/system/version", userToken));
        assertFalse(info.get("appVersion").asText().isBlank());
        assertEquals(latestMigrationVersion(), info.get("schemaVersion").asText());
        assertEquals(System.getProperty("java.version"), info.get("javaVersion").asText());
        assertTrue(info.get("runnerProtocolVersions").isArray());
        assertEquals(1, info.get("runnerProtocolVersions").get(0).asInt());
    }

    @Test
    void migrationLedgerIsAdminOnly() {
        ResponseEntity<String> denied = get("/api/v1/system/migrations", userToken);
        assertEquals(403, denied.getStatusCode().value(), denied.getBody());

        JsonNode migrations = data(get("/api/v1/system/migrations", adminToken));
        assertTrue(migrations.size() > 0);
        JsonNode latest = migrations.get(migrations.size() - 1);
        assertEquals(latestMigrationVersion(), latest.get("version").asText());
        assertEquals("SUCCESS", latest.get("state").asText());
        assertTrue(latest.hasNonNull("installedOn"));
    }

    @Test
    void lifecycleEventsRecordValidateAndListNewestFirst() {
        long firstId = data(post("/api/v1/system/lifecycle-events", adminToken, Map.of(
                "eventType", "install", "toVersion", "2.0.0", "status", "succeeded")))
                .get("id").asLong();

        JsonNode second = data(post("/api/v1/system/lifecycle-events", adminToken, Map.of(
                "eventType", "upgrade", "fromVersion", "2.0.0", "toVersion", "2.1.0",
                "status", "succeeded", "note", "rolling upgrade")));
        long secondId = second.get("id").asLong();
        assertTrue(secondId != firstId);

        JsonNode recent = data(get("/api/v1/system/lifecycle-events", adminToken));
        assertEquals(secondId, recent.get(0).get("id").asLong(), "newest event must come first");
        assertEquals("upgrade", recent.get(0).get("eventType").asText());
        assertEquals("rolling upgrade", recent.get(0).get("note").asText());
        assertEquals("admin", recent.get(0).get("operator").asText());
    }

    @Test
    void invalidEventTypeAndMissingStatusAreRejectedWithDetails() {
        ResponseEntity<String> badType = post("/api/v1/system/lifecycle-events", adminToken, Map.of(
                "eventType", "downgrade", "toVersion", "2.1.0", "status", "succeeded"));
        assertEquals(400, badType.getStatusCode().value(), badType.getBody());
        assertTrue(badType.getBody().contains("downgrade"), badType.getBody());
        assertTrue(badType.getBody().contains("install"), badType.getBody());

        ResponseEntity<String> noStatus = post("/api/v1/system/lifecycle-events", adminToken, Map.of(
                "eventType", "upgrade", "toVersion", "2.1.0"));
        assertEquals(400, noStatus.getStatusCode().value(), noStatus.getBody());
        assertTrue(noStatus.getBody().contains("status"), noStatus.getBody());
    }

    @Test
    void lifecycleLedgerIsAdminOnly() {
        ResponseEntity<String> denied = get("/api/v1/system/lifecycle-events", userToken);
        assertEquals(403, denied.getStatusCode().value(), denied.getBody());

        ResponseEntity<String> deniedPost = post("/api/v1/system/lifecycle-events", userToken, Map.of(
                "eventType", "upgrade", "toVersion", "2.1.0", "status", "succeeded"));
        assertEquals(403, deniedPost.getStatusCode().value(), deniedPost.getBody());
    }

    private JsonNode data(ResponseEntity<String> response) {
        assertEquals(200, response.getStatusCode().value(), response.getBody());
        try {
            JsonNode body = json.readTree(response.getBody());
            assertEquals(200, body.get("code").asInt(), response.getBody());
            return body.get("data");
        } catch (Exception e) {
            throw new AssertionError("unparseable response: " + response.getBody(), e);
        }
    }

    private ResponseEntity<String> get(String path, String token) {
        return exchange(path, token, null, HttpMethod.GET);
    }

    private ResponseEntity<String> post(String path, String token, Object body) {
        return exchange(path, token, body, HttpMethod.POST);
    }

    private ResponseEntity<String> exchange(String path, String token, Object body, HttpMethod method) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.setBearerAuth(token);
        headers.set("X-Workspace-Id", "1");
        try {
            String payload = body == null ? null : json.writeValueAsString(body);
            return rest.exchange(path, method, new HttpEntity<>(payload, headers), String.class);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
