package com.aiworker.notification;

import com.aiworker.aiworkerApplication;
import com.aiworker.auth.model.UserEntity;
import com.aiworker.auth.service.AuthService;
import com.aiworker.notification.service.NotificationService;
import com.aiworker.workspace.core.config.WorkspaceDefaults;
import com.fasterxml.jackson.databind.JsonNode;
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
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Phase 10.1 acceptance: notification inbox persisted per user, dedupe
 * refresh-to-unread, mute/off suppression, read/dismiss scoping and
 * preference round-trip over REST.
 */
@SpringBootTest(classes = aiworkerApplication.class,
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
                "spring.flyway.enabled=true",
                "spring.flyway.locations=classpath:db/migration/h2"
        })
@TestPropertySource(properties = {
        "spring.datasource.url=jdbc:h2:mem:p10_notify_${random.uuid};MODE=MySQL;DATABASE_TO_LOWER=TRUE;CASE_INSENSITIVE_IDENTIFIERS=TRUE;DB_CLOSE_DELAY=-1",
        "spring.ai.dashscope.api-key=test-key",
        "aiworker.jwt.secret=phase10-notification-secret-0123456789",
        "aiworker.feature-flag.refresh-ms=999999",
        "aiworker.workflow.dag-runtime.recovery-initial-delay-ms=3600000",
        "aiworker.notification.retention-initial-delay-ms=3600000",
        "aiworker.notification.retention-interval-ms=3600000"
})
class NotificationCenterAcceptanceTest {

    @Autowired TestRestTemplate rest;
    @Autowired AuthService authService;
    @Autowired NotificationService notifications;

    private UserEntity admin;
    private UserEntity other;
    private String adminToken;
    private String otherToken;

    @BeforeEach
    void setUp() {
        admin = authService.findByUsername("admin");
        assertNotNull(admin, "seeded admin user is required");
        adminToken = authService.generateToken(admin);

        String username = "notify-" + UUID.randomUUID().toString().substring(0, 8);
        UserEntity created = new UserEntity();
        created.setUsername(username);
        created.setPassword("Passw0rd!2345");
        created.setRole("user");
        other = authService.createUser(created);
        otherToken = authService.generateToken(other);
    }

    @Test
    void inboxIsScopedPerUserAndDedupeRefreshesUnread() {
        long ws = WorkspaceDefaults.id();
        publish(ws, admin.getId(), "run-failed:100");
        publish(ws, other.getId(), "run-failed:100");

        JsonNode adminInbox = data(get("/api/v1/notifications?status=unread", adminToken));
        assertEquals(1, adminInbox.size());
        assertEquals("run-failed:100", adminInbox.get(0).get("dedupeKey").asText());
        assertEquals(1, data(get("/api/v1/notifications/unread-count", adminToken)).get("count").asInt());

        long id = adminInbox.get(0).get("id").asLong();
        assertOk(post("/api/v1/notifications/" + id + "/read", adminToken, null));
        assertEquals(0, data(get("/api/v1/notifications/unread-count", adminToken)).get("count").asInt());

        // Re-publishing the same dedupe key flips the row back to unread, no duplicate.
        publish(ws, admin.getId(), "run-failed:100");
        JsonNode refreshed = data(get("/api/v1/notifications?status=unread", adminToken));
        assertEquals(1, refreshed.size());
        assertEquals(id, refreshed.get(0).get("id").asLong());

        JsonNode otherInbox = data(get("/api/v1/notifications", otherToken));
        assertEquals(1, otherInbox.size(), "other user must not see admin rows");
    }

    @Test
    void readAndDismissAreScopedToOwner() {
        long ws = WorkspaceDefaults.id();
        publish(ws, admin.getId(), "run-failed:200");
        long id = data(get("/api/v1/notifications", adminToken)).get(0).get("id").asLong();

        ResponseEntity<String> foreign = exchange("/api/v1/notifications/" + id + "/read", otherToken, null, HttpMethod.POST);
        assertEquals(404, foreign.getStatusCode().value(), foreign.getBody());

        assertOk(post("/api/v1/notifications/" + id + "/dismiss", adminToken, null));
        assertEquals(0, data(get("/api/v1/notifications?status=unread", adminToken)).size()
                + data(get("/api/v1/notifications?status=read", adminToken)).size());
        assertEquals(1, data(get("/api/v1/notifications?status=dismissed", adminToken)).size());
    }

    @Test
    void mutedCategoryAndOffDigestSuppressWrites() {
        long ws = WorkspaceDefaults.id();
        assertOk(put("/api/v1/notifications/preferences", adminToken,
                Map.of("category", "workflow_run_failed", "muted", true, "digestMode", "immediate")));

        assertTrue(notifications.publish(message(ws, admin.getId(), "workflow_run_failed", "run-failed:300"))
                == false || notifications.list(ws, admin.getId(), null, 10, 0).isEmpty());

        JsonNode prefs = data(get("/api/v1/notifications/preferences", adminToken));
        assertEquals(1, prefs.size());
        assertEquals("workflow_run_failed", prefs.get(0).get("category").asText());
        assertEquals(1, prefs.get(0).get("muted").asInt());

        assertOk(put("/api/v1/notifications/preferences", adminToken,
                Map.of("category", "workflow_run_failed", "muted", false, "digestMode", "off")));
        notifications.publish(message(ws, admin.getId(), "workflow_run_failed", "run-failed:301"));
        assertTrue(notifications.list(ws, admin.getId(), null, 50, 0).stream()
                .noneMatch(row -> "run-failed:301".equals(row.getDedupeKey())));

        ResponseEntity<String> rejected = put("/api/v1/notifications/preferences", adminToken,
                Map.of("category", "workflow_run_failed", "muted", false, "digestMode", "weekly"));
        assertEquals(400, rejected.getStatusCode().value(), rejected.getBody());
        assertTrue(rejected.getBody().contains("weekly"), rejected.getBody());
    }

    @Test
    void summaryEndpointStillReportsAggregates() {
        JsonNode summary = data(get("/api/v1/notifications/summary", adminToken));
        assertTrue(summary.has("pendingApprovals"));
        assertTrue(summary.has("stuckAgents"));
    }

    private void publish(long ws, long userId, String dedupeKey) {
        notifications.publish(message(ws, userId, "workflow_run_failed", dedupeKey));
    }

    private static NotificationService.NotificationMessage message(long ws, long userId,
                                                                  String category, String dedupeKey) {
        return new NotificationService.NotificationMessage(ws, userId, category, "error",
                "Run failed", "boom", "workflow_run", dedupeKey.substring(dedupeKey.indexOf(':') + 1),
                dedupeKey);
    }

    private JsonNode data(ResponseEntity<String> response) {
        assertEquals(200, response.getStatusCode().value(), response.getBody());
        try {
            JsonNode body = new com.fasterxml.jackson.databind.ObjectMapper().readTree(response.getBody());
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

    private ResponseEntity<String> put(String path, String token, Object body) {
        return exchange(path, token, body, HttpMethod.PUT);
    }

    private ResponseEntity<String> exchange(String path, String token, Object body, HttpMethod method) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.setBearerAuth(token);
        headers.set("X-Workspace-Id", String.valueOf(WorkspaceDefaults.id()));
        HttpEntity<Object> entity = new HttpEntity<>(body, headers);
        return rest.exchange(path, method, entity, String.class);
    }

    private void assertOk(ResponseEntity<String> response) {
        assertEquals(200, response.getStatusCode().value(), response.getBody());
    }
}
