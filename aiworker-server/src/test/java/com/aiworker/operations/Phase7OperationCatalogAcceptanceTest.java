package com.aiworker.operations;

import com.aiworker.aiworkerApplication;
import com.aiworker.audit.model.AuditEventEntity;
import com.aiworker.audit.repository.AuditEventMapper;
import com.aiworker.auth.model.UserEntity;
import com.aiworker.auth.repository.UserMapper;
import com.aiworker.auth.service.AuthService;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.TestPropertySource;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SpringBootTest(classes = aiworkerApplication.class,
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
                "spring.flyway.enabled=true",
                "spring.flyway.locations=classpath:db/migration/h2",
                "aiworker.operations.mcp.enabled=true"
        })
@TestPropertySource(properties = {
        "spring.datasource.url=jdbc:h2:mem:p7_acceptance_${random.uuid};MODE=MySQL;DATABASE_TO_LOWER=TRUE;CASE_INSENSITIVE_IDENTIFIERS=TRUE;DB_CLOSE_DELAY=-1",
        "spring.ai.dashscope.api-key=test-key",
        "aiworker.jwt.secret=phase7-acceptance-secret-0123456789",
        "aiworker.feature-flag.refresh-ms=999999",
        "aiworker.workflow.dag-runtime.recovery-initial-delay-ms=3600000"
})
class Phase7OperationCatalogAcceptanceTest {

    @LocalServerPort
    int port;
    @Autowired
    TestRestTemplate rest;
    @Autowired
    AuthService authService;
    @Autowired
    UserMapper users;
    @Autowired
    AuditEventMapper audits;
    @Autowired
    ObjectMapper json;

    private String adminToken;
    private String userToken;
    private Long testUserId;
    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10)).build();

    @BeforeEach
    void setUp() {
        UserEntity admin = authService.findByUsername("admin");
        adminToken = authService.generateToken(admin);

        UserEntity user = new UserEntity();
        user.setUsername("p7-" + UUID.randomUUID());
        user.setPassword("$2a$10$7JB720yubVSZvUI0rEqK/.VqGOZTH.ulu33dHOiBE8ByOhJIrdAu2");
        user.setNickname("Phase7");
        user.setRole("user");
        user.setEnabled(true);
        user.setDeleted(0);
        users.insert(user);
        testUserId = user.getId();
        userToken = authService.generateToken(user);
    }

    @AfterEach
    void tearDown() {
        if (testUserId != null) {
            users.deleteById(testUserId);
        }
    }

    @Test
    void restAndMcpShareCatalogPermissionsAndAudit() throws Exception {
        ResponseEntity<String> catalog = rest.exchange("/api/v1/operations", HttpMethod.GET,
                new HttpEntity<>(headers(adminToken)), String.class);
        assertEquals(HttpStatus.OK, catalog.getStatusCode());
        assertTrue(catalog.getBody().contains("workflow.list"));
        assertTrue(catalog.getBody().contains("requirement.list"));

        // REST: non-admin denied on an admin operation with actionable message.
        ResponseEntity<String> denied = rest.exchange(
                "/api/v1/operations/workflow.list/invoke", HttpMethod.POST,
                new HttpEntity<>("{\"arguments\":{}}", headers(userToken)), String.class);
        assertEquals(HttpStatus.FORBIDDEN, denied.getStatusCode());
        assertTrue(denied.getBody().contains("minRole=admin"), denied.getBody());
        assertTrue(denied.getBody().contains("username="), denied.getBody());

        // REST: non-admin allowed on a viewer operation.
        ResponseEntity<String> allowed = rest.exchange(
                "/api/v1/operations/requirement.list/invoke", HttpMethod.POST,
                new HttpEntity<>("{\"arguments\":{\"status\":\"open\"}}", headers(userToken)), String.class);
        assertEquals(HttpStatus.OK, allowed.getStatusCode(), allowed.getBody());

        // MCP: unauthenticated is rejected before the protocol.
        HttpResponse<String> anonymous = postMcp(null, null, initializeBody());
        assertEquals(401, anonymous.statusCode());

        // MCP: initialize + tools/list + tools/call.
        HttpResponse<String> initialize = postMcp(adminToken, null, initializeBody());
        assertEquals(200, initialize.statusCode(), initialize.body());
        String session = initialize.headers().firstValue("Mcp-Session-Id").orElse(null);

        HttpResponse<String> initialized = postMcp(adminToken, session,
                "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}");
        assertTrue(initialized.statusCode() == 200 || initialized.statusCode() == 202,
                "unexpected initialized status: " + initialized.statusCode());

        JsonNode listed = body(postMcp(adminToken, session,
                "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"tools/list\",\"params\":{}}"));
        assertTrue(text(listed).contains("requirement_list"), text(listed));

        JsonNode called = body(postMcp(adminToken, session,
                "{\"jsonrpc\":\"2.0\",\"id\":3,\"method\":\"tools/call\",\"params\":"
                        + "{\"name\":\"requirement_list\",\"arguments\":{}}}"));
        assertFalse(text(called).contains("\"isError\":true"), text(called));

        // MCP: non-admin gets the same denial as REST.
        JsonNode deniedCall = body(postMcp(userToken, session,
                "{\"jsonrpc\":\"2.0\",\"id\":4,\"method\":\"tools/call\",\"params\":"
                        + "{\"name\":\"workflow_list\",\"arguments\":{}}}"));
        assertTrue(text(deniedCall).contains("minRole=admin"), text(deniedCall));

        // Audit rows record both channels.
        List<AuditEventEntity> rows = audits.selectList(
                new LambdaQueryWrapper<AuditEventEntity>()
                        .eq(AuditEventEntity::getAction, "operation.invoke")
                        .eq(AuditEventEntity::getResourceId, "requirement.list"));
        assertTrue(rows.stream().anyMatch(row -> row.getDetailJson().contains("\"channel\":\"rest\"")),
                "no rest audit row: " + rows);
        assertTrue(rows.stream().anyMatch(row -> row.getDetailJson().contains("\"channel\":\"mcp-http\"")),
                "no mcp-http audit row: " + rows);
    }

    private HttpHeaders headers(String token) {
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(token);
        headers.set("X-Workspace-Id", "1");
        headers.setContentType(MediaType.APPLICATION_JSON);
        return headers;
    }

    private static String initializeBody() {
        return "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":{"
                + "\"protocolVersion\":\"2025-06-18\",\"capabilities\":{},"
                + "\"clientInfo\":{\"name\":\"p7\",\"version\":\"1\"}}}";
    }

    private HttpResponse<String> postMcp(String token, String session, String body) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder()
                .uri(URI.create("http://localhost:" + port + "/api/v1/mcp"))
                .timeout(Duration.ofSeconds(20))
                .header("Content-Type", "application/json")
                .header("Accept", "application/json, text/event-stream")
                .POST(HttpRequest.BodyPublishers.ofString(body));
        if (token != null) {
            builder.header("Authorization", "Bearer " + token);
        }
        if (session != null) {
            builder.header("Mcp-Session-Id", session);
        }
        return http.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }

    private JsonNode body(HttpResponse<String> response) throws Exception {
        String payload = response.body();
        if (payload != null && payload.contains("data:")) {
            StringBuilder jsonText = new StringBuilder();
            for (String line : payload.split("\\R")) {
                if (line.startsWith("data:")) {
                    jsonText.append(line.substring(5).trim());
                }
            }
            payload = jsonText.toString();
        }
        return json.readTree(payload);
    }

    private static String text(JsonNode node) {
        return node == null ? "" : node.toString();
    }
}
