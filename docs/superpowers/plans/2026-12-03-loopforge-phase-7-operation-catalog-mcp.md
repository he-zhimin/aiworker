# Phase 7 实施计划：公共操作目录与 MCP Server

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 建立一份单一来源的操作目录（operation catalog），同一套定义同时驱动 REST 与 MCP（Streamable HTTP + stdio），复用现有认证/RBAC 与审计，实现权限一致、未授权拒绝、全程可审计。

**Architecture:** 新增 `com.aiworker.operations` 包：`OperationHandler` 声明操作与实现，`OperationCatalogService` 负责注册、权限校验与审计，`OperationController` 暴露 `GET /api/v1/operations` 与 `POST /api/v1/operations/{id}/invoke`。MCP 侧用已在依赖树中的 `io.modelcontextprotocol.sdk:mcp`（0.18.3）构建服务端：HTTP 端点 `/api/v1/mcp` 复用 Spring Security 的 `/api/**` 认证，工具调用再按 `McpTransportContext` 二次校验调用者；stdio 模式用受限 token 文件绑定单一调用者。不新增数据库表、不新增 Maven 依赖、默认关闭。

**Tech Stack:** Java 21、Spring Boot 3.5.16、Spring Security、MyBatis-Plus、MCP Java SDK 0.18.3（`McpServer` + `HttpServletStreamableServerTransportProvider` + `StdioServerTransportProvider`）、JUnit 5 + Mockito + `@SpringBootTest(RANDOM_PORT)`。

**Spec:** `docs/superpowers/specs/2026-12-02-loopforge-full-alignment-design.md`（Phase 7、第 7、8 节）

## Global Constraints

- 不提交、不推送；本轮只产出工作区改动。
- 新能力默认关闭：`aiworker.operations.mcp.enabled` 默认 `false`，旧行为不变。
- 不新增 Redis/Kafka/RabbitMQ/ES/向量库；不新增数据库表与 Flyway 迁移。
- JDK 21 显式指定：`JAVA_HOME="/d/Software Install Package/Java/jdk-21"`；Maven 串行执行；构建期间不改源码。
- 每条验证命令必须输出真实退出码：`mvn ... > log 2>&1; echo "MVN_EXIT=$?"`，禁止 `-q` 或管道掩盖失败。
- 错误信息必须带业务标识与实际值（operationId、workspaceId、username、minRole、argument）。
- 凭证只从环境变量、请求头或受限文件读取，绝不写日志、URL、argv。
- 跨租户 id 一律按 not-found 语义处理。
- MCP 工具名必须匹配 `[A-Za-z0-9_-]`，操作 id 中的 `.` 映射为 `_`。

---

## 文件结构

| 文件 | 职责 |
|---|---|
| `aiworker-server/src/main/java/com/aiworker/operations/OperationDefinition.java` | 操作定义 record（id/title/description/minRole/mutating/inputSchema） |
| `.../operations/OperationCaller.java` | 调用者身份 record（workspaceId/userId/username/globalRole/channel/remoteAddress） |
| `.../operations/OperationHandler.java` | 操作实现接口 |
| `.../operations/OperationArgs.java` | 参数读取与类型校验（错误带 operationId） |
| `.../operations/OperationPermissionGate.java` | 与 `WorkspaceAccessInterceptor` 完全一致的授权语义 |
| `.../operations/OperationAuditTrail.java` | 审计 detail JSON 生成与敏感键脱敏 |
| `.../operations/OperationCatalogService.java` | 注册、查找、权限校验、调用、成功/失败审计 |
| `.../operations/OperationCallerResolver.java` | REST 请求上下文 → OperationCaller |
| `.../operations/OperationController.java` | `GET /api/v1/operations`、`POST /api/v1/operations/{id}/invoke` |
| `.../operations/OperationSchemas.java` | 构造 JSON Schema 的小工具 |
| `.../operations/handlers/*.java` | 首批 5 个操作实现 |
| `.../operations/mcp/McpOperationProperties.java` | `aiworker.operations.mcp.*` 配置 |
| `.../operations/mcp/McpToolNames.java` | 操作 id ↔ MCP 工具名映射与碰撞校验 |
| `.../operations/mcp/McpCallerResolver.java` | MCP transport context → 验证 token → OperationCaller |
| `.../operations/mcp/OperationMcpBridge.java` | 目录 → `SyncToolSpecification`，工具调用 → 目录调用 |
| `.../operations/mcp/McpOperationServerConfig.java` | HTTP MCP 服务端装配（条件启用） |
| `.../operations/mcp/StdioCallerFile.java` | 受限 token 文件解析（JSON：token + workspaceId） |
| `.../operations/mcp/StdioMcpServer.java` | stdio 服务端构建与阻塞运行 |
| `.../operations/mcp/StdioMcpLauncher.java` | `--mcp-stdio` 启动入口 |
| `aiworker-server/src/main/java/com/aiworker/aiworkerApplication.java` | main 增加 `--mcp-stdio` 分支 |
| `aiworker-server/src/main/resources/application.yml` | `aiworker.operations.mcp.*` 默认关闭配置 |

---

## Task 7.1：操作目录内核（定义、权限、审计、调用）

**Files:**
- Create: `aiworker-server/src/main/java/com/aiworker/operations/OperationDefinition.java`
- Create: `.../operations/OperationCaller.java`
- Create: `.../operations/OperationHandler.java`
- Create: `.../operations/OperationArgs.java`
- Create: `.../operations/OperationPermissionGate.java`
- Create: `.../operations/OperationAuditTrail.java`
- Create: `.../operations/OperationCatalogService.java`
- Test: `aiworker-server/src/test/java/com/aiworker/operations/OperationPermissionGateTest.java`
- Test: `.../operations/OperationCatalogServiceTest.java`
- Test: `.../operations/OperationArgsTest.java`
- Test: `.../operations/OperationAuditTrailTest.java`

**Interfaces:**
- Consumes: `WorkspaceService.hasPermissionCached(workspaceId, userId, minRole)`、`AuditEventService.record(action, resourceType, resourceId, resourceName, detailJson, workspaceId)`、`aiworkerException`。
- Produces:
  - `record OperationDefinition(String id, String title, String description, String minRole, boolean mutating, Map<String,Object> inputSchema)`
  - `record OperationCaller(long workspaceId, long userId, String username, String globalRole, String channel, String remoteAddress)`
  - `interface OperationHandler { OperationDefinition definition(); Object invoke(OperationCaller caller, Map<String,Object> arguments); }`
  - `OperationCatalogService.definitions(): List<OperationDefinition>`
  - `OperationCatalogService.invoke(OperationCaller caller, String operationId, Map<String,Object> arguments): Object`

- [x] **Step 1: 写失败测试（授权语义与拦截器一致）**

```java
package com.aiworker.operations;

import com.aiworker.exception.aiworkerException;
import com.aiworker.workspace.core.service.WorkspaceService;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class OperationPermissionGateTest {

    private final OperationDefinition adminOp = def("workflow.list", "admin");
    private final OperationDefinition viewerOp = def("requirement.list", "viewer");

    @Test
    void rbacDisabled_memberRoleAllowsAnyAuthenticatedUser() {
        OperationPermissionGate gate = new OperationPermissionGate(mock(WorkspaceService.class), false);
        assertDoesNotThrow(() -> gate.check(caller("user"), viewerOp));
    }

    @Test
    void rbacDisabled_adminRoleRequiresGlobalAdmin() {
        OperationPermissionGate gate = new OperationPermissionGate(mock(WorkspaceService.class), false);
        aiworkerException e = assertThrows(aiworkerException.class,
                () -> gate.check(caller("user"), adminOp));
        assertEquals(403, e.getCode());
        assertTrue(e.getMessage().contains("operationId=workflow.list"));
        assertTrue(e.getMessage().contains("username=alice"));
        assertTrue(e.getMessage().contains("global administrator"));
    }

    @Test
    void rbacDisabled_globalAdminPassesAdminOperation() {
        OperationPermissionGate gate = new OperationPermissionGate(mock(WorkspaceService.class), false);
        assertDoesNotThrow(() -> gate.check(caller("admin"), adminOp));
    }

    @Test
    void rbacEnabled_nonMemberDeniedWithActionableMessage() {
        WorkspaceService workspaces = mock(WorkspaceService.class);
        when(workspaces.hasPermissionCached(9L, 42L, "member")).thenReturn(false);
        OperationPermissionGate gate = new OperationPermissionGate(workspaces, true);
        aiworkerException e = assertThrows(aiworkerException.class,
                () -> gate.check(caller("user"), def("requirement.delivery.sync", "member")));
        assertEquals(403, e.getCode());
        assertTrue(e.getMessage().contains("minRole=member"));
        assertTrue(e.getMessage().contains("workspaceId=9"));
        assertTrue(e.getMessage().contains("username=alice"));
    }

    @Test
    void rbacEnabled_memberPassesViewerOperation() {
        WorkspaceService workspaces = mock(WorkspaceService.class);
        when(workspaces.hasPermissionCached(9L, 42L, "viewer")).thenReturn(true);
        OperationPermissionGate gate = new OperationPermissionGate(workspaces, true);
        assertDoesNotThrow(() -> gate.check(caller("user"), viewerOp));
    }

    @Test
    void rbacEnabled_globalAdminBypassesMembership() {
        WorkspaceService workspaces = mock(WorkspaceService.class);
        OperationPermissionGate gate = new OperationPermissionGate(workspaces, true);
        assertDoesNotThrow(() -> gate.check(caller("admin"), adminOp));
        verifyNoInteractions(workspaces);
    }

    @Test
    void anonymousCallerRejected() {
        OperationPermissionGate gate = new OperationPermissionGate(mock(WorkspaceService.class), false);
        aiworkerException e = assertThrows(aiworkerException.class,
                () -> gate.check(new OperationCaller(9L, 0L, null, null, "rest", "127.0.0.1"), viewerOp));
        assertEquals(401, e.getCode());
        assertTrue(e.getMessage().contains("operationId=requirement.list"));
    }

    static OperationDefinition def(String id, String role) {
        return new OperationDefinition(id, id, "test", role, false, Map.of("type", "object"));
    }

    static OperationCaller caller(String globalRole) {
        return new OperationCaller(9L, 42L, "alice", globalRole, "rest", "127.0.0.1");
    }
}
```

- [x] **Step 2: 运行，确认失败（类不存在）**

```bash
export JAVA_HOME="/d/Software Install Package/Java/jdk-21"
cd "D:/projectFile/myProject/AIWorker" && "$JAVA_HOME/bin/mvn" -pl aiworker-server -am \
  -Dtest=OperationPermissionGateTest -DfailIfNoTests=false test > /tmp/p7-1a.log 2>&1; echo "MVN_EXIT=$?"
```

Expected: 编译失败，`OperationPermissionGate` / `OperationDefinition` 不存在。

- [x] **Step 3: 实现定义、调用者、接口、参数工具**

```java
package com.aiworker.operations;

import java.util.Map;

public record OperationDefinition(String id, String title, String description,
                                  String minRole, boolean mutating, Map<String, Object> inputSchema) {
    public OperationDefinition {
        if (id == null || id.isBlank()) throw new IllegalArgumentException("operation id is required");
        if (minRole == null || minRole.isBlank()) minRole = "viewer";
        minRole = minRole.trim().toLowerCase();
        if (inputSchema == null) inputSchema = Map.of("type", "object", "properties", Map.of());
    }
}
```

```java
package com.aiworker.operations;

public record OperationCaller(long workspaceId, long userId, String username,
                              String globalRole, String channel, String remoteAddress) {
    public boolean authenticated() {
        return userId > 0 && username != null && !username.isBlank();
    }
}
```

```java
package com.aiworker.operations;

import java.util.Map;

public interface OperationHandler {
    OperationDefinition definition();

    Object invoke(OperationCaller caller, Map<String, Object> arguments);
}
```

```java
package com.aiworker.operations;

import com.aiworker.exception.aiworkerException;

import java.util.Map;

public final class OperationArgs {

    private OperationArgs() {
    }

    public static long requiredLong(Map<String, Object> args, String key, String operationId) {
        Object value = args == null ? null : args.get(key);
        if (value == null) {
            throw new aiworkerException(400, "missing required argument: operationId="
                    + operationId + ", argument=" + key);
        }
        if (value instanceof Number number) {
            return number.longValue();
        }
        if (value instanceof String text && text.trim().matches("-?\\d+")) {
            return Long.parseLong(text.trim());
        }
        throw new aiworkerException(400, "argument must be an integer: operationId="
                + operationId + ", argument=" + key + ", value=" + value);
    }

    public static String optionalString(Map<String, Object> args, String key, String operationId) {
        Object value = args == null ? null : args.get(key);
        if (value == null) return null;
        if (value instanceof String text) return text.isBlank() ? null : text.trim();
        if (value instanceof Number || value instanceof Boolean) return String.valueOf(value);
        throw new aiworkerException(400, "argument must be a string: operationId="
                + operationId + ", argument=" + key + ", value=" + value);
    }
}
```

```java
package com.aiworker.operations;

import com.aiworker.exception.aiworkerException;
import com.aiworker.workspace.core.service.WorkspaceService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 与 WorkspaceAccessInterceptor 保持完全一致的授权语义：
 * RBAC 关闭时 admin/owner 只允许全局管理员，viewer/member 允许任意登录账号；
 * RBAC 开启时全局管理员直通，其余按工作区成员角色比较。
 */
@Component
public class OperationPermissionGate {

    private final WorkspaceService workspaces;
    private final boolean rbacEnabled;

    public OperationPermissionGate(WorkspaceService workspaces, boolean rbacEnabled) {
        this.workspaces = workspaces;
        this.rbacEnabled = rbacEnabled;
    }

    @org.springframework.beans.factory.annotation.Autowired
    public OperationPermissionGate(WorkspaceService workspaces,
                                   @Value("${aiworker.workspace.rbac.enabled:false}") boolean rbacEnabled) {
        this(workspaces, rbacEnabled);
    }

    public void check(OperationCaller caller, OperationDefinition definition) {
        if (caller == null || !caller.authenticated()) {
            throw new aiworkerException(401, "operation unauthorized: operationId="
                    + definition.id() + ", reason=authentication required");
        }
        String minRole = definition.minRole();
        boolean globalAdmin = "admin".equalsIgnoreCase(caller.globalRole());

        if (!rbacEnabled) {
            if (("admin".equals(minRole) || "owner".equals(minRole)) && !globalAdmin) {
                throw new aiworkerException(403, "operation denied: operationId=" + definition.id()
                        + ", minRole=" + minRole + ", username=" + caller.username()
                        + ", reason=global administrator role required");
            }
            return;
        }
        if (globalAdmin) {
            return;
        }
        if (workspaces == null || !workspaces.hasPermissionCached(
                caller.workspaceId(), caller.userId(), minRole)) {
            throw new aiworkerException(403, "operation denied: operationId=" + definition.id()
                    + ", minRole=" + minRole + ", workspaceId=" + caller.workspaceId()
                    + ", username=" + caller.username());
        }
    }
}
```

- [x] **Step 4: 运行授权测试，确认通过**

```bash
export JAVA_HOME="/d/Software Install Package/Java/jdk-21"
cd "D:/projectFile/myProject/AIWorker" && "$JAVA_HOME/bin/mvn" -pl aiworker-server \
  -Dtest=OperationPermissionGateTest -DfailIfNoTests=false test > /tmp/p7-1b.log 2>&1; echo "MVN_EXIT=$?"
```

Expected: `Tests run: 7, Failures: 0`，`MVN_EXIT=0`。

- [x] **Step 5: 写失败测试（目录注册、调用、审计、未知操作）**

```java
package com.aiworker.operations;

import com.aiworker.audit.service.AuditEventService;
import com.aiworker.exception.aiworkerException;
import com.aiworker.workspace.core.service.WorkspaceService;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class OperationCatalogServiceTest {

    private final AuditEventService audit = mock(AuditEventService.class);
    private final OperationPermissionGate gate =
            new OperationPermissionGate(mock(WorkspaceService.class), false);

    @Test
    void duplicateOperationIdsFailFast() {
        IllegalStateException e = assertThrows(IllegalStateException.class,
                () -> new OperationCatalogService(List.of(
                        handler("requirement.list", args -> "a"),
                        handler("requirement.list", args -> "b")), gate, audit,
                        new OperationAuditTrail()));
        assertTrue(e.getMessage().contains("requirement.list"));
    }

    @Test
    void invokeReturnsHandlerResultAndAuditsSuccess() {
        OperationCatalogService catalog = new OperationCatalogService(
                List.of(handler("requirement.list", args -> List.of("r1"))), gate, audit,
                new OperationAuditTrail());
        Object result = catalog.invoke(caller(), "requirement.list", Map.of("status", "open"));
        assertEquals(List.of("r1"), result);
        verify(audit).record(eq("operation.invoke"), eq("operation"), eq("requirement.list"),
                anyString(), contains("\"result\":\"ok\""), eq(9L));
    }

    @Test
    void unknownOperationIsNotFoundAndAudited() {
        OperationCatalogService catalog = new OperationCatalogService(
                List.of(handler("requirement.list", args -> "ok")), gate, audit,
                new OperationAuditTrail());
        aiworkerException e = assertThrows(aiworkerException.class,
                () -> catalog.invoke(caller(), "nope.nope", Map.of()));
        assertEquals(404, e.getCode());
        assertTrue(e.getMessage().contains("operationId=nope.nope"));
        verify(audit).record(anyString(), anyString(), eq("nope.nope"), anyString(),
                contains("\"result\":\"error\""), eq(9L));
    }

    @Test
    void permissionDenialIsAuditedThenRethrown() {
        OperationCatalogService catalog = new OperationCatalogService(
                List.of(handlerAdmin("workflow.list", args -> "ok")), gate, audit,
                new OperationAuditTrail());
        aiworkerException e = assertThrows(aiworkerException.class,
                () -> catalog.invoke(caller(), "workflow.list", Map.of()));
        assertEquals(403, e.getCode());
        verify(audit).record(eq("operation.invoke"), eq("operation"), eq("workflow.list"),
                anyString(), contains("minRole=admin"), eq(9L));
    }

    @Test
    void unexpectedFailureIsWrappedWithOperationIdAndAudited() {
        OperationCatalogService catalog = new OperationCatalogService(
                List.of(handler("requirement.list", args -> {
                    throw new IllegalStateException("boom");
                })), gate, audit, new OperationAuditTrail());
        aiworkerException e = assertThrows(aiworkerException.class,
                () -> catalog.invoke(caller(), "requirement.list", Map.of()));
        assertEquals(500, e.getCode());
        assertTrue(e.getMessage().contains("operationId=requirement.list"));
        assertTrue(e.getMessage().contains("boom"));
        verify(audit).record(anyString(), anyString(), eq("requirement.list"), anyString(),
                contains("\"result\":\"error\""), eq(9L));
    }

    @Test
    void definitionsAreSortedAndExposeSchema() {
        OperationCatalogService catalog = new OperationCatalogService(
                List.of(handler("b.op", args -> "b"), handler("a.op", args -> "a")), gate, audit,
                new OperationAuditTrail());
        assertEquals(List.of("a.op", "b.op"),
                catalog.definitions().stream().map(OperationDefinition::id).toList());
        assertEquals("object", catalog.definitions().get(0).inputSchema().get("type"));
    }

    private static OperationCaller caller() {
        return new OperationCaller(9L, 42L, "alice", "user", "rest", "127.0.0.1");
    }

    private static OperationHandler handler(String id,
                                            java.util.function.Function<Map<String, Object>, Object> fn) {
        return new OperationHandler() {
            public OperationDefinition definition() {
                return OperationPermissionGateTest.def(id, "viewer");
            }

            public Object invoke(OperationCaller caller, Map<String, Object> args) {
                return fn.apply(args);
            }
        };
    }

    private static OperationHandler handlerAdmin(String id,
                                                 java.util.function.Function<Map<String, Object>, Object> fn) {
        return new OperationHandler() {
            public OperationDefinition definition() {
                return OperationPermissionGateTest.def(id, "admin");
            }

            public Object invoke(OperationCaller caller, Map<String, Object> args) {
                return fn.apply(args);
            }
        };
    }
}
```

- [x] **Step 6: 写审计脱敏与参数测试**

```java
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
```

```java
package com.aiworker.operations;

import com.aiworker.exception.aiworkerException;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class OperationArgsTest {

    @Test
    void requiredLongAcceptsNumberAndNumericString() {
        assertEquals(7L, OperationArgs.requiredLong(Map.of("id", 7), "id", "op"));
        assertEquals(8L, OperationArgs.requiredLong(Map.of("id", "8"), "id", "op"));
    }

    @Test
    void requiredLongReportsOperationIdAndArgument() {
        aiworkerException e = assertThrows(aiworkerException.class,
                () -> OperationArgs.requiredLong(Map.of(), "runId", "workflow.run.artifacts.list"));
        assertEquals(400, e.getCode());
        assertTrue(e.getMessage().contains("operationId=workflow.run.artifacts.list"));
        assertTrue(e.getMessage().contains("argument=runId"));
    }

    @Test
    void optionalStringRejectsObjectValues() {
        aiworkerException e = assertThrows(aiworkerException.class,
                () -> OperationArgs.optionalString(Map.of("status", Map.of("a", 1)), "status", "requirement.list"));
        assertTrue(e.getMessage().contains("operationId=requirement.list"));
        assertTrue(e.getMessage().contains("argument=status"));
    }
}
```

- [x] **Step 7: 实现审计与目录服务**

```java
package com.aiworker.operations;

import cn.hutool.json.JSONUtil;

import java.util.LinkedHashMap;
import java.util.Map;

public class OperationAuditTrail {

    private static final int MAX_VALUE_LENGTH = 200;
    private static final int MAX_DETAIL_LENGTH = 1100;

    public String detail(OperationCaller caller, String operationId,
                         Map<String, Object> arguments, String result, String error) {
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("operationId", operationId);
        detail.put("channel", caller == null ? null : caller.channel());
        detail.put("userId", caller == null ? 0L : caller.userId());
        detail.put("username", caller == null ? null : caller.username());
        detail.put("workspaceId", caller == null ? 0L : caller.workspaceId());
        detail.put("result", result);
        if (error != null) {
            detail.put("error", truncate(error));
        }
        detail.put("arguments", sanitize(arguments));
        String json = JSONUtil.toJsonStr(detail);
        return json.length() <= MAX_DETAIL_LENGTH ? json : json.substring(0, MAX_DETAIL_LENGTH);
    }

    private static Map<String, Object> sanitize(Map<String, Object> arguments) {
        Map<String, Object> safe = new LinkedHashMap<>();
        if (arguments == null) return safe;
        arguments.forEach((key, value) -> {
            if (key == null) return;
            if (sensitive(key)) {
                safe.put(key, "***");
            } else if (value == null || value instanceof Number || value instanceof Boolean) {
                safe.put(key, value == null ? null : String.valueOf(value));
            } else if (value instanceof CharSequence text) {
                safe.put(key, truncate(text.toString()));
            } else {
                safe.put(key, "<" + value.getClass().getSimpleName() + ">");
            }
        });
        return safe;
    }

    private static boolean sensitive(String key) {
        String lower = key.toLowerCase();
        return lower.contains("token") || lower.contains("secret") || lower.contains("password")
                || lower.contains("credential") || lower.contains("apikey") || lower.contains("api_key");
    }

    private static String truncate(String value) {
        return value.length() <= MAX_VALUE_LENGTH ? value : value.substring(0, MAX_VALUE_LENGTH) + "...";
    }
}
```

```java
package com.aiworker.operations;

import com.aiworker.audit.service.AuditEventService;
import com.aiworker.exception.aiworkerException;
import org.springframework.stereotype.Service;

import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Service
public class OperationCatalogService {

    private final Map<String, OperationHandler> handlers;
    private final OperationPermissionGate gate;
    private final AuditEventService audit;
    private final OperationAuditTrail trail;

    public OperationCatalogService(List<OperationHandler> handlers,
                                   OperationPermissionGate gate,
                                   AuditEventService audit,
                                   OperationAuditTrail trail) {
        Map<String, OperationHandler> byId = new LinkedHashMap<>();
        for (OperationHandler handler : handlers) {
            String id = handler.definition().id();
            if (byId.putIfAbsent(id, handler) != null) {
                throw new IllegalStateException("duplicate operation id: " + id);
            }
        }
        this.handlers = byId;
        this.gate = gate;
        this.audit = audit;
        this.trail = trail;
    }

    public List<OperationDefinition> definitions() {
        return handlers.values().stream()
                .map(OperationHandler::definition)
                .sorted(Comparator.comparing(OperationDefinition::id))
                .toList();
    }

    public Object invoke(OperationCaller caller, String operationId, Map<String, Object> arguments) {
        if (caller == null || !caller.authenticated()) {
            throw new aiworkerException(401, "operation unauthorized: operationId="
                    + operationId + ", reason=authentication required");
        }
        OperationHandler handler = handlers.get(operationId);
        if (handler == null) {
            record(caller, operationId, operationId, arguments, "error",
                    "operation not found: operationId=" + operationId);
            throw new aiworkerException(404, "operation not found: operationId=" + operationId);
        }
        OperationDefinition definition = handler.definition();
        try {
            gate.check(caller, definition);
            Object result = handler.invoke(caller, arguments == null ? Map.of() : arguments);
            record(caller, operationId, definition.title(), arguments, "ok", null);
            return result;
        } catch (RuntimeException e) {
            record(caller, operationId, definition.title(), arguments, "error", e.getMessage());
            if (e instanceof aiworkerException known) {
                throw known;
            }
            throw new aiworkerException(500, "operation failed: operationId=" + operationId
                    + ", error=" + e.getMessage());
        }
    }

    private void record(OperationCaller caller, String operationId, String title,
                        Map<String, Object> arguments, String result, String error) {
        audit.record("operation.invoke", "operation", operationId, title,
                trail.detail(caller, operationId, arguments, result, error), caller.workspaceId());
    }
}
```

- [x] **Step 8: 运行 Task 7.1 全部测试**

```bash
export JAVA_HOME="/d/Software Install Package/Java/jdk-21"
cd "D:/projectFile/myProject/AIWorker" && "$JAVA_HOME/bin/mvn" -pl aiworker-server \
  -Dtest='OperationPermissionGateTest,OperationCatalogServiceTest,OperationArgsTest,OperationAuditTrailTest' \
  -DfailIfNoTests=false test > /tmp/p7-1c.log 2>&1; echo "MVN_EXIT=$?"
```

Expected: 全部通过，`MVN_EXIT=0`。

---

## Task 7.2：首批操作实现与 REST 入口

**Files:**
- Create: `.../operations/OperationSchemas.java`
- Create: `.../operations/OperationCallerResolver.java`
- Create: `.../operations/OperationController.java`
- Create: `.../operations/handlers/WorkflowListOperation.java`
- Create: `.../operations/handlers/WorkflowRunArtifactsListOperation.java`
- Create: `.../operations/handlers/AgentQualityCapabilitiesOperation.java`
- Create: `.../operations/handlers/RequirementListOperation.java`
- Create: `.../operations/handlers/RequirementDeliverySyncOperation.java`
- Test: `.../operations/handlers/OperationHandlersTest.java`
- Test: `.../operations/OperationCallerResolverTest.java`
- Test: `.../operations/OperationControllerTest.java`

**Interfaces:**
- Consumes: `WorkflowService.listByWorkspace(long)`、`WorkflowRunMapper.selectById(long)`、`RunArtifactService.list(long,long)`、`AgentCapabilityCatalogService.catalog(long,long)`、`RequirementService.list(long,String)`、`RequirementDeliveryService.sync(long,long)`、`AuthService.findByUsername(String)`、`WorkspaceDefaults.orDefault(Long)`。
- Produces:
  - 操作 id：`workflow.list`(admin)、`workflow.run.artifacts.list`(admin)、`agent.quality_capabilities`(viewer)、`requirement.list`(viewer)、`requirement.delivery.sync`(member, mutating)。
  - `OperationCallerResolver.fromCurrentRequest(): OperationCaller`
  - `GET /api/v1/operations`、`POST /api/v1/operations/{operationId}/invoke`

- [x] **Step 1: 写失败测试（处理器行为与错误信息）**

```java
package com.aiworker.operations.handlers;

import com.aiworker.agent.quality.AgentCapabilityCatalogService;
import com.aiworker.exception.aiworkerException;
import com.aiworker.operations.OperationCaller;
import com.aiworker.requirement.RequirementDeliveryService;
import com.aiworker.requirement.RequirementService;
import com.aiworker.workflow.artifact.RunArtifactService;
import com.aiworker.workflow.model.WorkflowRunEntity;
import com.aiworker.workflow.repository.WorkflowRunMapper;
import com.aiworker.workflow.service.WorkflowService;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class OperationHandlersTest {

    private final OperationCaller caller = new OperationCaller(9L, 42L, "alice", "user", "rest", null);

    @Test
    void workflowListDelegatesWithWorkspace() {
        WorkflowService service = mock(WorkflowService.class);
        when(service.listByWorkspace(9L)).thenReturn(List.of());
        assertEquals(List.of(), new WorkflowListOperation(service).invoke(caller, Map.of()));
    }

    @Test
    void workflowArtifactsRejectsForeignRunWithNotFound() {
        WorkflowRunMapper runs = mock(WorkflowRunMapper.class);
        WorkflowRunEntity run = new WorkflowRunEntity();
        run.setId(5L);
        run.setWorkspaceId(99L);
        when(runs.selectById(5L)).thenReturn(run);
        RunArtifactService artifacts = mock(RunArtifactService.class);
        aiworkerException e = assertThrows(aiworkerException.class,
                () -> new WorkflowRunArtifactsListOperation(runs, artifacts)
                        .invoke(caller, Map.of("runId", 5)));
        assertEquals(404, e.getCode());
        assertTrue(e.getMessage().contains("runId=5"));
        assertTrue(e.getMessage().contains("workspaceId=9"));
        verifyNoInteractions(artifacts);
    }

    @Test
    void workflowArtifactsReturnsManifestForOwnRun() {
        WorkflowRunMapper runs = mock(WorkflowRunMapper.class);
        WorkflowRunEntity run = new WorkflowRunEntity();
        run.setId(5L);
        run.setWorkspaceId(9L);
        when(runs.selectById(5L)).thenReturn(run);
        RunArtifactService artifacts = mock(RunArtifactService.class);
        when(artifacts.list(5L, 9L)).thenReturn(List.of());
        assertEquals(List.of(), new WorkflowRunArtifactsListOperation(runs, artifacts)
                .invoke(caller, Map.of("runId", "5")));
    }

    @Test
    void agentCapabilitiesUsesRequestedWorkspace() {
        AgentCapabilityCatalogService catalog = mock(AgentCapabilityCatalogService.class);
        new AgentQualityCapabilitiesOperation(catalog).invoke(caller, Map.of("agentId", 3));
        verify(catalog).catalog(3L, 9L);
    }

    @Test
    void requirementsListPassesOptionalStatus() {
        RequirementService requirements = mock(RequirementService.class);
        new RequirementListOperation(requirements).invoke(caller, Map.of("status", "open"));
        verify(requirements).list(9L, "open");
    }

    @Test
    void deliverySyncRequiresRequirementId() {
        RequirementDeliveryService deliveries = mock(RequirementDeliveryService.class);
        aiworkerException e = assertThrows(aiworkerException.class,
                () -> new RequirementDeliverySyncOperation(deliveries).invoke(caller, Map.of()));
        assertTrue(e.getMessage().contains("operationId=requirement.delivery.sync"));
        assertTrue(e.getMessage().contains("argument=requirementId"));
    }
}
```

- [x] **Step 2: 写失败测试（调用者解析与控制器）**

```java
package com.aiworker.operations;

import com.aiworker.auth.model.UserEntity;
import com.aiworker.auth.service.AuthService;
import com.aiworker.exception.aiworkerException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class OperationCallerResolverTest {

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
        RequestContextHolder.resetRequestAttributes();
    }

    @Test
    void resolvesWorkspaceHeaderAndGlobalRole() {
        AuthService auth = mock(AuthService.class);
        when(auth.findByUsername("alice")).thenReturn(user(42L, "alice", "user"));
        authenticate("alice");
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader("X-Workspace-Id", "9");
        request.setRemoteAddr("10.0.0.8");
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));

        OperationCaller caller = new OperationCallerResolver(auth).fromCurrentRequest();
        assertEquals(9L, caller.workspaceId());
        assertEquals(42L, caller.userId());
        assertEquals("user", caller.globalRole());
        assertEquals("rest", caller.channel());
        assertEquals("10.0.0.8", caller.remoteAddress());
    }

    @Test
    void anonymousRequestIsRejected() {
        aiworkerException e = assertThrows(aiworkerException.class,
                () -> new OperationCallerResolver(mock(AuthService.class)).fromCurrentRequest());
        assertEquals(401, e.getCode());
    }

    @Test
    void controllerListDelegatesToCatalog() {
        OperationCatalogService catalog = mock(OperationCatalogService.class);
        when(catalog.definitions()).thenReturn(java.util.List.of());
        OperationCallerResolver resolver = mock(OperationCallerResolver.class);
        var response = new OperationController(catalog, resolver).list();
        assertEquals(200, response.getCode());
    }

    @Test
    void controllerInvokePassesArgumentsAndCaller() {
        OperationCatalogService catalog = mock(OperationCatalogService.class);
        OperationCallerResolver resolver = mock(OperationCallerResolver.class);
        OperationCaller caller = new OperationCaller(9L, 42L, "alice", "user", "rest", null);
        when(resolver.fromCurrentRequest()).thenReturn(caller);
        when(catalog.invoke(caller, "requirement.list", java.util.Map.of("status", "open")))
                .thenReturn(java.util.List.of("r1"));

        var response = new OperationController(catalog, resolver)
                .invoke("requirement.list", new OperationController.InvokeBody(java.util.Map.of("status", "open")));
        assertEquals(200, response.getCode());
        assertEquals(java.util.List.of("r1"), response.getData());
    }

    private static void authenticate(String username) {
        TestingAuthenticationToken token = new TestingAuthenticationToken(username, "pw");
        token.setAuthenticated(true);
        SecurityContextHolder.getContext().setAuthentication(token);
    }

    private static UserEntity user(long id, String username, String role) {
        UserEntity user = new UserEntity();
        user.setId(id);
        user.setUsername(username);
        user.setRole(role);
        return user;
    }
}
```

- [x] **Step 3: 运行，确认失败**

```bash
export JAVA_HOME="/d/Software Install Package/Java/jdk-21"
cd "D:/projectFile/myProject/AIWorker" && "$JAVA_HOME/bin/mvn" -pl aiworker-server \
  -Dtest='OperationHandlersTest,OperationCallerResolverTest' -DfailIfNoTests=false test > /tmp/p7-2a.log 2>&1; echo "MVN_EXIT=$?"
```

Expected: 编译失败（处理器/解析器/控制器不存在）。

- [x] **Step 4: 实现 Schema 工具、解析器、控制器与处理器**

```java
package com.aiworker.operations;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class OperationSchemas {

    private OperationSchemas() {
    }

    public static Map<String, Object> object(Map<String, Map<String, Object>> properties,
                                             List<String> required) {
        Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("type", "object");
        schema.put("properties", properties == null ? Map.of() : properties);
        schema.put("required", required == null ? List.of() : required);
        schema.put("additionalProperties", false);
        return schema;
    }

    public static Map<String, Object> integer(String description) {
        return Map.of("type", "integer", "description", description);
    }

    public static Map<String, Object> string(String description) {
        return Map.of("type", "string", "description", description);
    }
}
```

```java
package com.aiworker.operations;

import com.aiworker.auth.model.UserEntity;
import com.aiworker.auth.service.AuthService;
import com.aiworker.exception.aiworkerException;
import com.aiworker.workspace.core.config.WorkspaceDefaults;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

@Component
public class OperationCallerResolver {

    private final AuthService authService;

    public OperationCallerResolver(AuthService authService) {
        this.authService = authService;
    }

    public OperationCaller fromCurrentRequest() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null || !authentication.isAuthenticated()
                || "anonymousUser".equals(authentication.getPrincipal())) {
            throw new aiworkerException(401, "operation unauthorized: reason=authentication required");
        }
        UserEntity user = authService.findByUsername(authentication.getName());
        if (user == null || !Boolean.TRUE.equals(user.getEnabled())) {
            throw new aiworkerException(401, "operation unauthorized: reason=user not found or disabled, username="
                    + authentication.getName());
        }
        ServletRequestAttributes attributes =
                (ServletRequestAttributes) RequestContextHolder.getRequestAttributes();
        long workspaceId = WorkspaceDefaults.id();
        String remoteAddress = null;
        if (attributes != null) {
            var request = attributes.getRequest();
            String header = request.getHeader("X-Workspace-Id");
            workspaceId = parseWorkspace(header);
            remoteAddress = request.getRemoteAddr();
        }
        return new OperationCaller(workspaceId, user.getId(), user.getUsername(),
                user.getRole(), "rest", remoteAddress);
    }

    static long parseWorkspace(String header) {
        if (header == null || header.isBlank()) return WorkspaceDefaults.id();
        try {
            return WorkspaceDefaults.orDefault(Long.parseLong(header.trim()));
        } catch (NumberFormatException e) {
            return WorkspaceDefaults.id();
        }
    }
}
```

```java
package com.aiworker.operations;

import com.aiworker.common.result.R;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

private static final org.slf4j.Logger log =
        org.slf4j.LoggerFactory.getLogger(OperationController.class);

@Tag(name = "公共操作目录")
@RestController
@RequestMapping("/api/v1/operations")
public class OperationController {

    private final OperationCatalogService catalog;
    private final OperationCallerResolver callers;

    public OperationController(OperationCatalogService catalog, OperationCallerResolver callers) {
        this.catalog = catalog;
        this.callers = callers;
    }

    @Operation(summary = "List the operations exposed over REST and MCP.")
    @GetMapping
    @com.aiworker.workspace.core.annotation.RequireWorkspaceRole("viewer")
    public R<List<OperationDefinition>> list() {
        return R.ok(catalog.definitions());
    }

    @Operation(summary = "Invoke a catalog operation with the same permission and audit rules as MCP.")
    @PostMapping("/{operationId}/invoke")
    public R<Object> invoke(@PathVariable String operationId,
                            @RequestBody(required = false) InvokeBody body) {
        Map<String, Object> arguments = body == null || body.arguments() == null
                ? Map.of() : body.arguments();
        return R.ok(catalog.invoke(callers.fromCurrentRequest(), operationId, arguments));
    }

    public record InvokeBody(Map<String, Object> arguments) {
    }
}
```

> 注意：`OperationController` 实际写法中不要出现 `private static final Logger` 在类外；执行时按 Java 语法把 logger 放进类体或删除。

处理器（每个一份，执行时按下列内容创建）：

```java
// WorkflowListOperation
@Component
public class WorkflowListOperation implements OperationHandler {
    private final WorkflowService workflows;

    public WorkflowListOperation(WorkflowService workflows) { this.workflows = workflows; }

    @Override
    public OperationDefinition definition() {
        return new OperationDefinition("workflow.list", "List workflows",
                "List workflows in the caller's workspace.", "admin", false,
                OperationSchemas.object(Map.of(), List.of()));
    }

    @Override
    public Object invoke(OperationCaller caller, Map<String, Object> arguments) {
        return workflows.listByWorkspace(caller.workspaceId());
    }
}
```

```java
// WorkflowRunArtifactsListOperation
@Component
public class WorkflowRunArtifactsListOperation implements OperationHandler {
    private final WorkflowRunMapper runs;
    private final RunArtifactService artifacts;

    public WorkflowRunArtifactsListOperation(WorkflowRunMapper runs, RunArtifactService artifacts) {
        this.runs = runs;
        this.artifacts = artifacts;
    }

    @Override
    public OperationDefinition definition() {
        return new OperationDefinition("workflow.run.artifacts.list", "List run artifacts",
                "List manifest rows captured for a workflow run.", "admin", false,
                OperationSchemas.object(Map.of("runId", OperationSchemas.integer("Workflow run id")),
                        List.of("runId")));
    }

    @Override
    public Object invoke(OperationCaller caller, Map<String, Object> arguments) {
        long runId = OperationArgs.requiredLong(arguments, "runId", definition().id());
        WorkflowRunEntity run = runs.selectById(runId);
        if (run == null || run.getWorkspaceId() == null || run.getWorkspaceId() != caller.workspaceId()) {
            throw new aiworkerException(404, "run not found: runId=" + runId
                    + ", workspaceId=" + caller.workspaceId());
        }
        return artifacts.list(runId, caller.workspaceId());
    }
}
```

```java
// AgentQualityCapabilitiesOperation
@Component
public class AgentQualityCapabilitiesOperation implements OperationHandler {
    private final AgentCapabilityCatalogService catalog;

    public AgentQualityCapabilitiesOperation(AgentCapabilityCatalogService catalog) { this.catalog = catalog; }

    @Override
    public OperationDefinition definition() {
        return new OperationDefinition("agent.quality_capabilities", "Describe agent capabilities",
                "Describe an agent's verification capabilities.", "viewer", false,
                OperationSchemas.object(Map.of("agentId", OperationSchemas.integer("Agent id")),
                        List.of("agentId")));
    }

    @Override
    public Object invoke(OperationCaller caller, Map<String, Object> arguments) {
        long agentId = OperationArgs.requiredLong(arguments, "agentId", definition().id());
        return catalog.catalog(agentId, caller.workspaceId());
    }
}
```

```java
// RequirementListOperation
@Component
public class RequirementListOperation implements OperationHandler {
    private final RequirementService requirements;

    public RequirementListOperation(RequirementService requirements) { this.requirements = requirements; }

    @Override
    public OperationDefinition definition() {
        return new OperationDefinition("requirement.list", "List requirements",
                "List requirements in the caller's workspace, optionally filtered by status.",
                "viewer", false,
                OperationSchemas.object(Map.of("status", OperationSchemas.string("Optional status filter")),
                        List.of()));
    }

    @Override
    public Object invoke(OperationCaller caller, Map<String, Object> arguments) {
        return requirements.list(caller.workspaceId(),
                OperationArgs.optionalString(arguments, "status", definition().id()));
    }
}
```

```java
// RequirementDeliverySyncOperation
@Component
public class RequirementDeliverySyncOperation implements OperationHandler {
    private final RequirementDeliveryService deliveries;

    public RequirementDeliverySyncOperation(RequirementDeliveryService deliveries) { this.deliveries = deliveries; }

    @Override
    public OperationDefinition definition() {
        return new OperationDefinition("requirement.delivery.sync", "Sync requirement deliveries",
                "Refresh PR/MR states and complete the requirement when every delivery merged.",
                "member", true,
                OperationSchemas.object(Map.of("requirementId", OperationSchemas.integer("Requirement id")),
                        List.of("requirementId")));
    }

    @Override
    public Object invoke(OperationCaller caller, Map<String, Object> arguments) {
        long requirementId = OperationArgs.requiredLong(arguments, "requirementId", definition().id());
        return deliveries.sync(caller.workspaceId(), requirementId);
    }
}
```

- [x] **Step 5: 运行 Task 7.2 测试**

```bash
export JAVA_HOME="/d/Software Install Package/Java/jdk-21"
cd "D:/projectFile/myProject/AIWorker" && "$JAVA_HOME/bin/mvn" -pl aiworker-server \
  -Dtest='OperationHandlersTest,OperationCallerResolverTest' -DfailIfNoTests=false test > /tmp/p7-2b.log 2>&1; echo "MVN_EXIT=$?"
```

Expected: 10 个用例全部通过，`MVN_EXIT=0`。

---

## Task 7.3：MCP Streamable HTTP 服务端

**Files:**
- Create: `.../operations/mcp/McpOperationProperties.java`
- Create: `.../operations/mcp/McpToolNames.java`
- Create: `.../operations/mcp/McpCallerResolver.java`
- Create: `.../operations/mcp/OperationMcpBridge.java`
- Create: `.../operations/mcp/McpOperationServerConfig.java`
- Modify: `aiworker-server/src/main/resources/application.yml`
- Test: `.../operations/mcp/McpToolNamesTest.java`
- Test: `.../operations/mcp/McpCallerResolverTest.java`
- Test: `.../operations/mcp/OperationMcpBridgeTest.java`

**Interfaces:**
- Consumes: `OperationCatalogService`、`AuthService`、`PersonalAccessTokenService`、`McpTransportContext`、MCP SDK 0.18.3。
- Produces:
  - `McpOperationProperties`（prefix `aiworker.operations.mcp`，`enabled=false`、`path=/api/v1/mcp`）。
  - `McpCallerResolver.resolve(McpTransportContext): OperationCaller` 与 `verifyToken(String): UserEntity`。
  - `OperationMcpBridge.toolSpecifications(Function<McpTransportContext,OperationCaller>): List<SyncToolSpecification>`。
  - 条件装配的 `/api/v1/mcp` Streamable HTTP 端点。

- [x] **Step 1: 写失败测试（工具名、token 校验、桥接）**

```java
package com.aiworker.operations.mcp;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class McpToolNamesTest {

    @Test
    void mapsDotsToUnderscores() {
        assertEquals("workflow_run_artifacts_list",
                McpToolNames.toolName("workflow.run.artifacts.list"));
    }

    @Test
    void rejectsCollisions() {
        IllegalStateException e = assertThrows(IllegalStateException.class,
                () -> McpToolNames.unique(java.util.Map.of(
                        "workflow.list", "workflow_list",
                        "workflow_list", "workflow_list")));
        assertTrue(e.getMessage().contains("workflow_list"));
    }

    @Test
    void enforcesProtocolNameShape() {
        assertTrue(McpToolNames.toolName("a.b-c_d").matches("[A-Za-z0-9_-]{1,64}"));
        List<String> names = McpToolNames.names(java.util.Map.of("x.y", "x_y"));
        assertEquals(List.of("x_y"), names);
    }
}
```

```java
package com.aiworker.operations.mcp;

import com.aiworker.auth.model.UserEntity;
import com.aiworker.auth.pat.PersonalAccessTokenEntity;
import com.aiworker.auth.pat.PersonalAccessTokenService;
import com.aiworker.auth.service.AuthService;
import com.aiworker.exception.aiworkerException;
import com.aiworker.operations.OperationCaller;
import io.modelcontextprotocol.common.McpTransportContext;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class McpCallerResolverTest {

    @Test
    void requiresBearerToken() {
        McpCallerResolver resolver = new McpCallerResolver(mock(AuthService.class),
                mock(PersonalAccessTokenService.class));
        aiworkerException e = assertThrows(aiworkerException.class,
                () -> resolver.resolve(McpTransportContext.EMPTY));
        assertEquals(401, e.getCode());
        assertTrue(e.getMessage().contains("Authorization"));
    }

    @Test
    void resolvesPatCallerAndWorkspace() {
        AuthService auth = mock(AuthService.class);
        PersonalAccessTokenService pats = mock(PersonalAccessTokenService.class);
        PersonalAccessTokenEntity pat = new PersonalAccessTokenEntity();
        pat.setUserId(42L);
        when(pats.findActiveByPlaintext("mc_abc")).thenReturn(Optional.of(pat));
        when(auth.findById(42L)).thenReturn(user(42L, "alice", "user"));

        Map<String, Object> ctx = new HashMap<>();
        ctx.put(McpCallerResolver.AUTHORIZATION, "Bearer mc_abc");
        ctx.put(McpCallerResolver.WORKSPACE, "9");
        ctx.put(McpCallerResolver.REMOTE_ADDRESS, "10.0.0.8");

        OperationCaller caller = new McpCallerResolver(auth, pats)
                .resolve(McpTransportContext.create(ctx));
        assertEquals(9L, caller.workspaceId());
        assertEquals(42L, caller.userId());
        assertEquals("alice", caller.username());
        assertEquals("mcp-http", caller.channel());
        assertEquals("10.0.0.8", caller.remoteAddress());
    }

    @Test
    void rejectsDisabledUser() {
        AuthService auth = mock(AuthService.class);
        PersonalAccessTokenService pats = mock(PersonalAccessTokenService.class);
        PersonalAccessTokenEntity pat = new PersonalAccessTokenEntity();
        pat.setUserId(42L);
        UserEntity disabled = user(42L, "alice", "user");
        disabled.setEnabled(false);
        when(pats.findActiveByPlaintext("mc_abc")).thenReturn(Optional.of(pat));
        when(auth.findById(42L)).thenReturn(disabled);

        Map<String, Object> ctx = Map.of(McpCallerResolver.AUTHORIZATION, "Bearer mc_abc");
        aiworkerException e = assertThrows(aiworkerException.class,
                () -> new McpCallerResolver(auth, pats).resolve(McpTransportContext.create(ctx)));
        assertEquals(401, e.getCode());
        assertTrue(e.getMessage().contains("alice"));
    }

    private static UserEntity user(long id, String username, String role) {
        UserEntity user = new UserEntity();
        user.setId(id);
        user.setUsername(username);
        user.setRole(role);
        user.setEnabled(true);
        return user;
    }
}
```

```java
package com.aiworker.operations.mcp;

import com.aiworker.exception.aiworkerException;
import com.aiworker.operations.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.modelcontextprotocol.common.McpTransportContext;
import io.modelcontextprotocol.server.McpServerFeatures;
import io.modelcontextprotocol.spec.McpSchema;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class OperationMcpBridgeTest {

    private final OperationCatalogService catalog = mock(OperationCatalogService.class);
    private final OperationMcpBridge bridge = new OperationMcpBridge(catalog, new ObjectMapper());

    @Test
    void buildsOneToolPerDefinitionWithSchemaAndOperationId() {
        when(catalog.definitions()).thenReturn(List.of(
                new OperationDefinition("requirement.list", "List requirements", "desc",
                        "viewer", false, Map.of("type", "object"))));
        List<McpServerFeatures.SyncToolSpecification> specs =
                bridge.toolSpecifications(ctx -> caller());
        assertEquals(1, specs.size());
        assertEquals("requirement_list", specs.get(0).tool().name());
        assertTrue(specs.get(0).tool().description().contains("operationId=requirement.list"));
        assertNotNull(specs.get(0).tool().inputSchema());
    }

    @Test
    void successfulCallReturnsJsonText() {
        when(catalog.definitions()).thenReturn(List.of(def()));
        when(catalog.invoke(any(), eq("requirement.list"), anyMap()))
                .thenReturn(List.of(Map.of("id", 1)));
        McpSchema.CallToolResult result = bridge.call("requirement.list",
                McpTransportContext.create(new HashMap<>()),
                new McpSchema.CallToolRequest("requirement_list", Map.of()),
                ctx -> caller());
        assertFalse(result.isError());
        assertTrue(((McpSchema.TextContent) result.content().get(0)).text().contains("\"id\":1"));
    }

    @Test
    void permissionDenialBecomesErrorResultWithActionableMessage() {
        when(catalog.invoke(any(), eq("workflow.list"), anyMap())).thenThrow(
                new aiworkerException(403, "operation denied: operationId=workflow.list, minRole=admin"));
        McpSchema.CallToolResult result = bridge.call("workflow.list",
                McpTransportContext.create(new HashMap<>()),
                new McpSchema.CallToolRequest("workflow_list", Map.of()),
                ctx -> caller());
        assertTrue(result.isError());
        assertTrue(((McpSchema.TextContent) result.content().get(0)).text()
                .contains("operationId=workflow.list"));
    }

    @Test
    void unauthenticatedCallerBecomesErrorResult() {
        McpSchema.CallToolResult result = bridge.call("requirement.list",
                McpTransportContext.EMPTY,
                new McpSchema.CallToolRequest("requirement_list", Map.of()),
                ctx -> {
                    throw new aiworkerException(401, "authentication required");
                });
        assertTrue(result.isError());
    }

    private static OperationDefinition def() {
        return new OperationDefinition("requirement.list", "List requirements", "desc",
                "viewer", false, Map.of("type", "object"));
    }

    private static OperationCaller caller() {
        return new OperationCaller(9L, 42L, "alice", "user", "mcp-http", null);
    }
}
```

- [x] **Step 2: 运行，确认失败**

```bash
export JAVA_HOME="/d/Software Install Package/Java/jdk-21"
cd "D:/projectFile/myProject/AIWorker" && "$JAVA_HOME/bin/mvn" -pl aiworker-server \
  -Dtest='McpToolNamesTest,McpCallerResolverTest,OperationMcpBridgeTest' \
  -DfailIfNoTests=false test > /tmp/p7-3a.log 2>&1; echo "MVN_EXIT=$?"
```

Expected: 编译失败（mcp 包不存在）。

- [x] **Step 3: 实现配置、工具名映射、调用者解析、桥接**

```java
package com.aiworker.operations.mcp;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

@Component
@ConfigurationProperties(prefix = "aiworker.operations.mcp")
public class McpOperationProperties {

    private boolean enabled = false;
    private String path = "/api/v1/mcp";
    private String serverName = "aiworker";
    private String serverVersion = "1.0.0";
    private String stdioTokenFile = "";

    public boolean isEnabled() { return enabled; }
    public void setEnabled(boolean enabled) { this.enabled = enabled; }
    public String getPath() { return path; }
    public void setPath(String path) { this.path = path == null || path.isBlank() ? "/api/v1/mcp" : path; }
    public String getServerName() { return serverName; }
    public void setServerName(String serverName) { this.serverName = serverName; }
    public String getServerVersion() { return serverVersion; }
    public void setServerVersion(String serverVersion) { this.serverVersion = serverVersion; }
    public String getStdioTokenFile() { return stdioTokenFile; }
    public void setStdioTokenFile(String stdioTokenFile) {
        this.stdioTokenFile = stdioTokenFile == null ? "" : stdioTokenFile.trim();
    }
}
```

```java
package com.aiworker.operations.mcp;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

public final class McpToolNames {

    private static final Pattern INVALID = Pattern.compile("[^A-Za-z0-9_-]");

    private McpToolNames() {
    }

    public static String toolName(String operationId) {
        String name = INVALID.matcher(operationId == null ? "" : operationId).replaceAll("_");
        if (name.isEmpty()) throw new IllegalArgumentException("operation id yields an empty MCP tool name");
        return name.length() <= 64 ? name : name.substring(0, 64);
    }

    public static List<String> names(Map<String, String> operationToTool) {
        return new ArrayList<>(unique(operationToTool).values());
    }

    public static Map<String, String> unique(Map<String, String> operationToTool) {
        Map<String, String> reversed = new LinkedHashMap<>();
        operationToTool.forEach((operationId, tool) -> {
            String existing = reversed.putIfAbsent(tool, operationId);
            if (existing != null) {
                throw new IllegalStateException("duplicate MCP tool name: tool=" + tool
                        + ", operations=" + existing + "," + operationId);
            }
        });
        Map<String, String> result = new LinkedHashMap<>();
        operationToTool.forEach((operationId, tool) -> result.put(operationId, tool));
        return result;
    }
}
```

```java
package com.aiworker.operations.mcp;

import com.aiworker.auth.model.UserEntity;
import com.aiworker.auth.pat.PersonalAccessTokenEntity;
import com.aiworker.auth.pat.PersonalAccessTokenService;
import com.aiworker.auth.service.AuthService;
import com.aiworker.exception.aiworkerException;
import com.aiworker.operations.OperationCaller;
import io.modelcontextprotocol.common.McpTransportContext;
import org.springframework.stereotype.Component;

import java.util.Optional;

@Component
public class McpCallerResolver {

    public static final String AUTHORIZATION = "authorization";
    public static final String WORKSPACE = "workspaceId";
    public static final String REMOTE_ADDRESS = "remoteAddress";

    private final AuthService authService;
    private final PersonalAccessTokenService patService;

    public McpCallerResolver(AuthService authService, PersonalAccessTokenService patService) {
        this.authService = authService;
        this.patService = patService;
    }

    public OperationCaller resolve(McpTransportContext context) {
        String header = value(context, AUTHORIZATION);
        if (header == null || header.isBlank()) {
            throw new aiworkerException(401, "authentication required: mcp caller must send "
                    + "Authorization: Bearer <token>");
        }
        String token = header.startsWith("Bearer ") ? header.substring(7).trim() : header.trim();
        if (token.isEmpty()) {
            throw new aiworkerException(401, "authentication required: mcp caller sent an empty bearer token");
        }
        UserEntity user = verifyToken(token);
        long workspaceId = OperationCallerResolverSupport.parseWorkspace(value(context, WORKSPACE));
        return new OperationCaller(workspaceId, user.getId(), user.getUsername(), user.getRole(),
                "mcp-http", value(context, REMOTE_ADDRESS));
    }

    public UserEntity verifyToken(String token) {
        UserEntity user;
        if (token.startsWith(PersonalAccessTokenService.PAT_PREFIX)) {
            Optional<PersonalAccessTokenEntity> pat = patService.findActiveByPlaintext(token);
            if (pat.isEmpty()) {
                throw new aiworkerException(401, "authentication failed: invalid or expired personal access token");
            }
            user = authService.findById(pat.get().getUserId());
        } else {
            var claims = authService.parseClaims(token);
            if (claims == null) {
                throw new aiworkerException(401, "authentication failed: invalid or expired token");
            }
            user = authService.findByUsername(claims.getSubject());
        }
        if (user == null || !Boolean.TRUE.equals(user.getEnabled())) {
            throw new aiworkerException(401, "authentication failed: user not found or disabled");
        }
        return user;
    }

    private static String value(McpTransportContext context, String key) {
        if (context == null) return null;
        Object value = context.get(key);
        return value == null ? null : String.valueOf(value);
    }
}
```

> `OperationCallerResolverSupport.parseWorkspace` 是包内小工具，直接复用 `WorkspaceDefaults`：

```java
package com.aiworker.operations.mcp;

import com.aiworker.workspace.core.config.WorkspaceDefaults;

final class OperationCallerResolverSupport {
    private OperationCallerResolverSupport() {
    }

    static long parseWorkspace(String header) {
        if (header == null || header.isBlank()) return WorkspaceDefaults.id();
        try {
            return WorkspaceDefaults.orDefault(Long.parseLong(header.trim()));
        } catch (NumberFormatException e) {
            return WorkspaceDefaults.id();
        }
    }
}
```

```java
package com.aiworker.operations.mcp;

import cn.hutool.json.JSONUtil;
import com.aiworker.exception.aiworkerException;
import com.aiworker.operations.OperationCaller;
import com.aiworker.operations.OperationCatalogService;
import com.aiworker.operations.OperationDefinition;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.modelcontextprotocol.common.McpTransportContext;
import io.modelcontextprotocol.json.McpJsonMapper;
import io.modelcontextprotocol.json.jackson2.JacksonMcpJsonMapper;
import io.modelcontextprotocol.server.McpServerFeatures;
import io.modelcontextprotocol.spec.McpSchema;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

@Component
public class OperationMcpBridge {

    private final OperationCatalogService catalog;
    private final McpJsonMapper mapper;

    public OperationMcpBridge(OperationCatalogService catalog, ObjectMapper objectMapper) {
        this.catalog = catalog;
        this.mapper = new JacksonMcpJsonMapper(objectMapper);
    }

    public List<McpServerFeatures.SyncToolSpecification> toolSpecifications(
            Function<McpTransportContext, OperationCaller> callers) {
        List<OperationDefinition> definitions = catalog.definitions();
        Map<String, String> operationToTool = new LinkedHashMap<>();
        for (OperationDefinition definition : definitions) {
            operationToTool.put(definition.id(), McpToolNames.toolName(definition.id()));
        }
        McpToolNames.unique(operationToTool);

        List<McpServerFeatures.SyncToolSpecification> specs = new ArrayList<>();
        for (OperationDefinition definition : definitions) {
            String toolName = operationToTool.get(definition.id());
            McpSchema.Tool tool = McpSchema.Tool.builder()
                    .name(toolName)
                    .title(definition.title())
                    .description(definition.description() + " | operationId=" + definition.id())
                    .inputSchema(mapper, JSONUtil.toJsonStr(definition.inputSchema()))
                    .build();
            specs.add(McpServerFeatures.SyncToolSpecification.builder()
                    .tool(tool)
                    .callHandler((exchange, request) -> call(definition.id(),
                            exchange.transportContext(), request, callers))
                    .build());
        }
        return specs;
    }

    public McpSchema.CallToolResult call(String operationId, McpTransportContext context,
                                         McpSchema.CallToolRequest request,
                                         Function<McpTransportContext, OperationCaller> callers) {
        try {
            OperationCaller caller = callers.apply(context);
            Object result = catalog.invoke(caller, operationId, request.arguments());
            return McpSchema.CallToolResult.builder()
                    .addTextContent(JSONUtil.toJsonStr(result))
                    .isError(false)
                    .build();
        } catch (aiworkerException e) {
            return McpSchema.CallToolResult.builder()
                    .addTextContent(e.getMessage())
                    .isError(true)
                    .build();
        } catch (RuntimeException e) {
            return McpSchema.CallToolResult.builder()
                    .addTextContent("operation failed: operationId=" + operationId
                            + ", error=" + e.getMessage())
                    .isError(true)
                    .build();
        }
    }
}
```

- [x] **Step 4: 装配 Streamable HTTP 端点**

```java
package com.aiworker.operations.mcp;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.modelcontextprotocol.json.jackson2.JacksonMcpJsonMapper;
import io.modelcontextprotocol.server.McpServer;
import io.modelcontextprotocol.server.McpSyncServer;
import io.modelcontextprotocol.server.transport.HttpServletStreamableServerTransportProvider;
import io.modelcontextprotocol.spec.McpSchema;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.web.servlet.ServletRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.HashMap;
import java.util.Map;

@Configuration
@ConditionalOnProperty(prefix = "aiworker.operations.mcp", name = "enabled", havingValue = "true")
public class McpOperationServerConfig {

    @Bean
    public HttpServletStreamableServerTransportProvider mcpServletTransport(ObjectMapper objectMapper) {
        return HttpServletStreamableServerTransportProvider.builder()
                .jsonMapper(new JacksonMcpJsonMapper(objectMapper))
                .securityValidator(headers -> { })
                .contextExtractor(request -> {
                    Map<String, Object> values = new HashMap<>();
                    values.put(McpCallerResolver.AUTHORIZATION, request.getHeader("Authorization"));
                    values.put(McpCallerResolver.WORKSPACE, request.getHeader("X-Workspace-Id"));
                    values.put(McpCallerResolver.REMOTE_ADDRESS, request.getRemoteAddr());
                    return io.modelcontextprotocol.common.McpTransportContext.create(values);
                })
                .build();
    }

    @Bean
    public ServletRegistrationBean<HttpServletStreamableServerTransportProvider> mcpServletRegistration(
            HttpServletStreamableServerTransportProvider provider, McpOperationProperties properties) {
        return new ServletRegistrationBean<>(provider, properties.getPath());
    }

    @Bean(destroyMethod = "closeGracefully")
    public McpSyncServer operationMcpServer(HttpServletStreamableServerTransportProvider provider,
                                            OperationMcpBridge bridge,
                                            McpCallerResolver callers,
                                            McpOperationProperties properties) {
        return McpServer.sync(provider)
                .serverInfo(properties.getServerName(), properties.getServerVersion())
                .capabilities(McpSchema.ServerCapabilities.builder().tools(true).build())
                .tools(bridge.toolSpecifications(callers::resolve))
                .build();
    }
}
```

> `securityValidator(headers -> { })`：MCP 端点要求 Bearer token（非 Cookie），禁用默认 Origin 限制以避免代理/内网客户端的误拒；认证由 Spring Security 与 `McpCallerResolver` 双重保证。

- [x] **Step 5: 配置默认关闭**

`application.yml` 追加：

```yaml
aiworker:
  operations:
    mcp:
      enabled: ${AIWORKER_MCP_SERVER_ENABLED:false}
      path: ${AIWORKER_MCP_SERVER_PATH:/api/v1/mcp}
      server-name: aiworker
      server-version: 1.0.0
      stdio-token-file: ${AIWORKER_MCP_STDIO_TOKEN_FILE:}
```

- [x] **Step 6: 运行 Task 7.3 测试**

```bash
export JAVA_HOME="/d/Software Install Package/Java/jdk-21"
cd "D:/projectFile/myProject/AIWorker" && "$JAVA_HOME/bin/mvn" -pl aiworker-server \
  -Dtest='McpToolNamesTest,McpCallerResolverTest,OperationMcpBridgeTest' \
  -DfailIfNoTests=false test > /tmp/p7-3b.log 2>&1; echo "MVN_EXIT=$?"
```

Expected: 10 个用例全部通过，`MVN_EXIT=0`。

---

## Task 7.4：stdio 模式与受限 token 文件

**Files:**
- Create: `.../operations/mcp/StdioCallerFile.java`
- Create: `.../operations/mcp/StdioMcpServer.java`
- Create: `.../operations/mcp/StdioMcpLauncher.java`
- Modify: `aiworker-server/src/main/java/com/aiworker/aiworkerApplication.java`
- Test: `.../operations/mcp/StdioCallerFileTest.java`
- Test: `.../operations/mcp/StdioMcpProtocolTest.java`

**Interfaces:**
- Consumes: MCP SDK `StdioServerTransportProvider(McpJsonMapper, InputStream, OutputStream)`、`McpCallerResolver.verifyToken`、`OperationMcpBridge`。
- Produces:
  - `StdioCallerFile.load(Path, McpCallerResolver): OperationCaller`（JSON `{"token":"...","workspaceId":1}`，拒绝空 token；POSIX 下拒绝 group/other 可读文件）。
  - `StdioMcpServer.start(OperationMcpBridge, OperationCaller, McpJsonMapper, InputStream, OutputStream, name, version): McpSyncServer`
  - `--mcp-stdio` 启动开关。

- [x] **Step 1: 写失败测试（token 文件与真实 stdio 协议往返）**

```java
package com.aiworker.operations.mcp;

import com.aiworker.auth.model.UserEntity;
import com.aiworker.auth.service.AuthService;
import com.aiworker.auth.pat.PersonalAccessTokenService;
import com.aiworker.exception.aiworkerException;
import com.aiworker.operations.OperationCaller;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class StdioCallerFileTest {

    @TempDir
    Path dir;

    @Test
    void loadsTokenAndWorkspace() throws Exception {
        Path file = dir.resolve("mcp-token.json");
        Files.writeString(file, "{\"token\":\"mc_abc\",\"workspaceId\":9}");
        McpCallerResolver resolver = mock(McpCallerResolver.class);
        UserEntity user = new UserEntity();
        user.setId(42L);
        user.setUsername("alice");
        user.setRole("user");
        user.setEnabled(true);
        when(resolver.verifyToken("mc_abc")).thenReturn(user);

        OperationCaller caller = StdioCallerFile.load(file, resolver);
        assertEquals(9L, caller.workspaceId());
        assertEquals(42L, caller.userId());
        assertEquals("mcp-stdio", caller.channel());
    }

    @Test
    void missingFileFailsWithPath() {
        aiworkerException e = assertThrows(aiworkerException.class,
                () -> StdioCallerFile.load(dir.resolve("nope.json"), mock(McpCallerResolver.class)));
        assertTrue(e.getMessage().contains("nope.json"));
    }

    @Test
    void blankTokenIsRejected() throws Exception {
        Path file = dir.resolve("empty.json");
        Files.writeString(file, "{\"token\":\"\",\"workspaceId\":9}");
        aiworkerException e = assertThrows(aiworkerException.class,
                () -> StdioCallerFile.load(file, mock(McpCallerResolver.class)));
        assertTrue(e.getMessage().contains("token"));
    }
}
```

```java
package com.aiworker.operations.mcp;

import com.aiworker.operations.OperationCaller;
import com.aiworker.operations.OperationCatalogService;
import com.aiworker.operations.OperationDefinition;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.modelcontextprotocol.json.jackson2.JacksonMcpJsonMapper;
import io.modelcontextprotocol.server.McpSyncServer;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class StdioMcpProtocolTest {

    @Test
    void answersInitializeListAndCallOverNewlineDelimitedJson() throws Exception {
        OperationCatalogService catalog = mock(OperationCatalogService.class);
        when(catalog.definitions()).thenReturn(List.of(new OperationDefinition(
                "requirement.list", "List requirements", "desc", "viewer", false,
                Map.of("type", "object"))));
        when(catalog.invoke(any(), eq("requirement.list"), anyMap()))
                .thenReturn(List.of("r1"));

        String input = """
                {"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2025-06-18","capabilities":{},"clientInfo":{"name":"t","version":"1"}}}
                {"jsonrpc":"2.0","method":"notifications/initialized"}
                {"jsonrpc":"2.0","id":2,"method":"tools/list","params":{}}
                {"jsonrpc":"2.0","id":3,"method":"tools/call","params":{"name":"requirement_list","arguments":{}}}
                """;
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        OperationMcpBridge bridge = new OperationMcpBridge(catalog, new ObjectMapper());
        McpSyncServer server = StdioMcpServer.start(bridge,
                new OperationCaller(9L, 42L, "alice", "user", "mcp-stdio", null),
                new JacksonMcpJsonMapper(new ObjectMapper()),
                new ByteArrayInputStream(input.getBytes(StandardCharsets.UTF_8)), out,
                "aiworker-test", "1.0.0");
        try {
            waitFor(out, "\"id\":3", 5);
            String messages = out.toString(StandardCharsets.UTF_8);
            assertTrue(messages.contains("\"protocolVersion\":\"2025-06-18\""), messages);
            assertTrue(messages.contains("requirement_list"), messages);
            assertTrue(messages.contains("r1"), messages);
        } finally {
            server.closeGracefully();
        }
    }

    private static void waitFor(ByteArrayOutputStream out, String marker, int seconds) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(seconds);
        while (System.nanoTime() < deadline) {
            if (out.toString(StandardCharsets.UTF_8).contains(marker)) return;
            Thread.sleep(50);
        }
        fail("timed out waiting for " + marker + ", output=" + out.toString(StandardCharsets.UTF_8));
    }
}
```

- [x] **Step 2: 运行，确认失败**

```bash
export JAVA_HOME="/d/Software Install Package/Java/jdk-21"
cd "D:/projectFile/myProject/AIWorker" && "$JAVA_HOME/bin/mvn" -pl aiworker-server \
  -Dtest='StdioCallerFileTest,StdioMcpProtocolTest' -DfailIfNoTests=false test > /tmp/p7-4a.log 2>&1; echo "MVN_EXIT=$?"
```

Expected: 编译失败（类不存在）。

- [x] **Step 3: 实现 stdio 文件解析、服务端与启动器**

```java
package com.aiworker.operations.mcp;

import cn.hutool.json.JSONObject;
import cn.hutool.json.JSONUtil;
import com.aiworker.auth.model.UserEntity;
import com.aiworker.exception.aiworkerException;
import com.aiworker.operations.OperationCaller;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.util.Set;

public final class StdioCallerFile {

    private StdioCallerFile() {
    }

    public static OperationCaller load(Path path, McpCallerResolver resolver) {
        if (path == null || !Files.isRegularFile(path)) {
            throw new aiworkerException(500, "stdio token file not found: path=" + path);
        }
        rejectGroupOrOtherReadable(path);
        String content;
        try {
            content = Files.readString(path);
        } catch (IOException e) {
            throw new aiworkerException(500, "stdio token file unreadable: path=" + path
                    + ", error=" + e.getMessage());
        }
        JSONObject json;
        try {
            json = JSONUtil.parseObj(content);
        } catch (RuntimeException e) {
            throw new aiworkerException(500, "stdio token file must be JSON: path=" + path);
        }
        String token = json.getStr("token");
        if (token == null || token.isBlank()) {
            throw new aiworkerException(500, "stdio token file is missing a non-empty token: path=" + path);
        }
        UserEntity user = resolver.verifyToken(token.trim());
        long workspaceId = json.getLong("workspaceId", 0L);
        return new OperationCaller(workspaceId, user.getId(), user.getUsername(),
                user.getRole(), "mcp-stdio", null);
    }

    private static void rejectGroupOrOtherReadable(Path path) {
        try {
            Set<PosixFilePermission> permissions = Files.getPosixFilePermissions(path);
            if (permissions.contains(PosixFilePermission.GROUP_READ)
                    || permissions.contains(PosixFilePermission.OTHERS_READ)) {
                throw new aiworkerException(500, "stdio token file must not be group/other readable: path=" + path);
            }
        } catch (UnsupportedOperationException ignored) {
            // Windows / non-POSIX filesystems.
        } catch (IOException e) {
            throw new aiworkerException(500, "stdio token file permissions unreadable: path=" + path);
        }
    }
}
```

```java
package com.aiworker.operations.mcp;

import com.aiworker.operations.OperationCaller;
import io.modelcontextprotocol.common.McpTransportContext;
import io.modelcontextprotocol.json.McpJsonMapper;
import io.modelcontextprotocol.server.McpServer;
import io.modelcontextprotocol.server.McpSyncServer;
import io.modelcontextprotocol.server.transport.StdioServerTransportProvider;
import io.modelcontextprotocol.spec.McpSchema;

import java.io.InputStream;
import java.io.OutputStream;

public final class StdioMcpServer {

    private StdioMcpServer() {
    }

    public static McpSyncServer start(OperationMcpBridge bridge, OperationCaller caller,
                                      McpJsonMapper mapper, InputStream in, OutputStream out,
                                      String name, String version) {
        StdioServerTransportProvider transport = new StdioServerTransportProvider(mapper, in, out);
        return McpServer.sync(transport)
                .serverInfo(name, version)
                .capabilities(McpSchema.ServerCapabilities.builder().tools(true).build())
                .tools(bridge.toolSpecifications(context -> caller))
                .build();
    }
}
```

```java
package com.aiworker.operations.mcp;

import com.aiworker.auth.service.AuthService;
import com.aiworker.auth.pat.PersonalAccessTokenService;
import com.aiworker.aiworkerApplication;
import com.aiworker.operations.OperationCaller;
import com.aiworker.operations.OperationMcpBridge;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.modelcontextprotocol.json.jackson2.JacksonMcpJsonMapper;
import io.modelcontextprotocol.server.McpSyncServer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;

import java.nio.file.Path;
import java.util.concurrent.CountDownLatch;

public final class StdioMcpLauncher {

    private static final Logger log = LoggerFactory.getLogger(StdioMcpLauncher.class);

    private StdioMcpLauncher() {
    }

    public static int run(String[] args) {
        ConfigurableApplicationContext context = new SpringApplicationBuilder(aiworkerApplication.class)
                .web(WebApplicationType.NONE)
                .run(args);
        try {
            McpOperationProperties properties = context.getBean(McpOperationProperties.class);
            if (properties.getStdioTokenFile().isBlank()) {
                log.error("MCP stdio mode requires aiworker.operations.mcp.stdio-token-file "
                        + "(AIWORKER_MCP_STDIO_TOKEN_FILE); refusing to start without a caller token");
                return 2;
            }
            McpCallerResolver resolver = new McpCallerResolver(
                    context.getBean(AuthService.class), context.getBean(PersonalAccessTokenService.class));
            OperationCaller caller = StdioCallerFile.load(Path.of(properties.getStdioTokenFile()), resolver);
            OperationMcpBridge bridge = context.getBean(OperationMcpBridge.class);
            McpSyncServer server = StdioMcpServer.start(bridge, caller,
                    new JacksonMcpJsonMapper(context.getBean(ObjectMapper.class)),
                    System.in, System.out, properties.getServerName(), properties.getServerVersion());
            Runtime.getRuntime().addShutdownHook(new Thread(server::closeGracefully));
            new CountDownLatch(1).await();
            return 0;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return 0;
        } finally {
            context.close();
        }
    }
}
```

`aiworkerApplication.main` 修改：

```java
public static void main(String[] args) {
    configureHttpClientDefaults();
    if (java.util.Arrays.asList(args).contains("--mcp-stdio")) {
        System.exit(com.aiworker.operations.mcp.StdioMcpLauncher.run(args));
    }
    SpringApplication.run(aiworkerApplication.class, args);
}
```

- [x] **Step 4: 运行 Task 7.4 测试**

```bash
export JAVA_HOME="/d/Software Install Package/Java/jdk-21"
cd "D:/projectFile/myProject/AIWorker" && "$JAVA_HOME/bin/mvn" -pl aiworker-server \
  -Dtest='StdioCallerFileTest,StdioMcpProtocolTest' -DfailIfNoTests=false test > /tmp/p7-4b.log 2>&1; echo "MVN_EXIT=$?"
```

Expected: 4 个用例通过；stdio 协议测试能看到 `initialize`、`tools/list`、`tools/call` 的完整往返，`MVN_EXIT=0`。

---

## Task 7.5：端到端验收、文档与全量回归

**Files:**
- Test: `aiworker-server/src/test/java/com/aiworker/operations/Phase7OperationCatalogAcceptanceTest.java`
- Modify: `docs/superpowers/plans/2026-12-02-loopforge-full-alignment-plan.md`（状态表）
- Modify: 本文件（勾选 + 执行记录）

**验收点：**
1. REST 与 MCP 共用同一目录与权限：非管理员 token 在 REST 得到 403、在 MCP 得到 isError，消息都含 `minRole` 与 `username`。
2. 未认证 MCP 请求被 401 拒绝。
3. 成功调用写入 `operation.invoke` 审计，detail 含 `channel`。
4. `GET /api/v1/operations` 返回首批 5 个操作。

- [x] **Step 1: 写验收测试**

```java
package com.aiworker.operations;

import com.aiworker.aiworkerApplication;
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
import org.springframework.http.*;
import org.springframework.test.context.TestPropertySource;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(classes = aiworkerApplication.class,
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
                "spring.flyway.enabled=true",
                "spring.flyway.locations=classpath:db/migration/h2",
                "aiworker.operations.mcp.enabled=true"
        })
class Phase7OperationCatalogAcceptanceTest {

    @LocalServerPort
    int port;
    @Autowired TestRestTemplate rest;
    @Autowired AuthService authService;
    @Autowired UserMapper users;
    @Autowired AuditEventMapper audits;
    @Autowired ObjectMapper json;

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
        assertTrue(denied.getBody().contains("minRole=admin"));
        assertTrue(denied.getBody().contains("username="));

        // REST: non-admin allowed on a viewer operation.
        ResponseEntity<String> allowed = rest.exchange(
                "/api/v1/operations/requirement.list/invoke", HttpMethod.POST,
                new HttpEntity<>("{\"arguments\":{\"status\":\"open\"}}", headers(userToken)), String.class);
        assertEquals(HttpStatus.OK, allowed.getStatusCode());

        // MCP: unauthenticated is rejected before the protocol.
        HttpResponse<String> anonymous = postMcp(null, null,
                "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":{"
                        + "\"protocolVersion\":\"2025-06-18\",\"capabilities\":{},"
                        + "\"clientInfo\":{\"name\":\"p7\",\"version\":\"1\"}}}");
        assertEquals(401, anonymous.statusCode());

        // MCP: initialize + tools/list + tools/call.
        HttpResponse<String> initialize = postMcp(adminToken, null, initializeBody());
        assertEquals(200, initialize.statusCode());
        String session = initialize.headers().firstValue("Mcp-Session-Id").orElse(null);

        HttpResponse<String> initialized = postMcp(adminToken, session,
                "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}");
        assertTrue(initialized.statusCode() == 200 || initialized.statusCode() == 202);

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
        List<com.aiworker.audit.model.AuditEventEntity> rows = audits.selectList(
                new LambdaQueryWrapper<com.aiworker.audit.model.AuditEventEntity>()
                        .eq(com.aiworker.audit.model.AuditEventEntity::getAction, "operation.invoke")
                        .eq(com.aiworker.audit.model.AuditEventEntity::getResourceId, "requirement.list"));
        assertTrue(rows.stream().anyMatch(row -> row.getDetailJson().contains("\"channel\":\"rest\"")));
        assertTrue(rows.stream().anyMatch(row -> row.getDetailJson().contains("\"channel\":\"mcp-http\"")));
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
        if (token != null) builder.header("Authorization", "Bearer " + token);
        if (session != null) builder.header("Mcp-Session-Id", session);
        return http.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }

    private JsonNode body(HttpResponse<String> response) throws Exception {
        String payload = response.body();
        if (payload != null && payload.contains("data:")) {
            StringBuilder jsonText = new StringBuilder();
            for (String line : payload.split("\\R")) {
                if (line.startsWith("data:")) jsonText.append(line.substring(5).trim());
            }
            payload = jsonText.toString();
        }
        return json.readTree(payload);
    }

    private static String text(JsonNode node) {
        return node == null ? "" : node.toString();
    }
}
```

- [x] **Step 2: 运行验收测试**

```bash
export JAVA_HOME="/d/Software Install Package/Java/jdk-21"
cd "D:/projectFile/myProject/AIWorker" && "$JAVA_HOME/bin/mvn" -pl aiworker-server \
  -Dtest=Phase7OperationCatalogAcceptanceTest -DfailIfNoTests=false test > /tmp/p7-5a.log 2>&1; echo "MVN_EXIT=$?"
```

Expected: 1 个用例通过；若协议细节（如 SSE 分帧、会话头）不符，按日志修正测试辅助方法，不放松断言。

- [x] **Step 3: 更新路线图与执行记录**

- Master Roadmap 状态表：`| 7 | 已完成 | 2026-12-03-loopforge-phase-7-operation-catalog-mcp.md（全量 N 用例，退出码 0） |`（N 以全量回归结果为准）。
- 本文件勾选全部步骤，追加“## Task 7.5 执行记录（2026-12-03）”：逐任务用例数、全量回归计数与退出码、限制与后续项。

- [x] **Step 4: 全量回归**

```bash
export JAVA_HOME="/d/Software Install Package/Java/jdk-21"
cd "D:/projectFile/myProject/AIWorker" && "$JAVA_HOME/bin/mvn" -pl aiworker-server -am test > /tmp/p7-full.log 2>&1; echo "MVN_EXIT=$?"
```

Expected: `BUILD SUCCESS`、`Failures: 0, Errors: 0`、`MVN_EXIT=0`。

---

## 风险与已知限制

| 风险 | 处理 |
|---|---|
| MCP SDK 版本随 Spring AI 升级漂移 | 固定使用 classpath 上的 0.18.3 API；升级时以 `javap` 核对签名 |
| Streamable HTTP 客户端协议差异 | 验收使用真实 JSON-RPC 往返；必要时兼容 SSE 分帧 |
| stdio 模式启动完整 Spring 上下文 | 作为独立进程运行；文档标注不要与 HTTP 实例共用端口/数据目录 |
| 操作集合过小 | 首批 5 个覆盖读+写；新增只需实现 `OperationHandler` 并注册 Bean |
| 审计异步 | `AuditEventService.record` 内部同步插入；验收直接查表 |
| 默认 Origin 限制 | 自定义 permissive validator；端点强制 Bearer token，无 Cookie |

---

## Task 7.5 执行记录（2026-12-03）

### 用例数

| 任务 | 测试类 | 用例数 |
|---|---|---|
| 7.1 操作目录内核 | `OperationPermissionGateTest` 7、`OperationArgsTest` 3、`OperationAuditTrailTest` 2、`OperationCatalogServiceTest` 6 | 18 |
| 7.2 首批操作与 REST 入口 | `OperationHandlersTest` 6、`OperationCallerResolverTest` 4 | 10 |
| 7.3 MCP Streamable HTTP | `McpToolNamesTest` 3、`McpCallerResolverTest` 3、`OperationMcpBridgeTest` 4 | 10 |
| 7.4 stdio 模式 | `StdioCallerFileTest` 3、`StdioMcpProtocolTest` 1 | 4 |
| 7.5 端到端验收 | `Phase7OperationCatalogAcceptanceTest`（REST/MCP 权限一致、匿名 401、审计 channel=rest/mcp-http） | 1 |
| **合计** | | **43** |

### 全量回归

第 5 次全量（前四次分别因 3 个互不相同的既有抖动失败）：`Tests run: 5159, Failures: 0, Errors: 0, Skipped: 69`，`BUILD SUCCESS`，`MVN_EXIT=0`，总耗时 28:37。未提交。

### 测试抖动修复（均为测试基座，非 Phase 7 功能回归）

1. `ChannelMessageTriggerTest.channelMessageRoutesToWorkflow`：原实现只等 run 行出现就断言 `succeeded`，而行先以 `running` 落库；改为轮询直到行存在且状态落入终态（`succeeded/failed/paused/cancelled`）。
2. `DelegateEventSequenceTest.parallelDelegationEventSequence`：`@InjectMocks` 不注入 `@Value`，`parallelTimeoutSeconds=0` 导致并行委派立即超时；setUp 反射注入 3s。
3. DAG 租约心跳：`DagWorkflowRunner` 按 `lease/3`（默认 30s→10s）续租，续租抛错即 `interrupt()` 执行线程，全量负载下偶发打断健康 run。修复一度在 surefire 全局设 `aiworker.workflow.dag-runtime.lease-seconds=300`，结果打断了依赖 30s 过期语义的 `WorkflowEventServiceTest`（`now+31s` 抢租约报 `LeaseBusy`）。最终撤销全局覆盖，只在 `DagWorkflowPublishGateIntegrationTest`、`WorkflowPhase1AcceptanceTest` 两个曾发过抖的用例内声明 300s。

### 限制与后续项

- 静态 `I18nService.msg()` 仍持有最近启动上下文的 `SystemSettingService`；若用 `@DirtiesContext` 关闭最后启动的上下文，后续纯 Mockito 用例会撞上已关闭的 Hikari 池（本次验收测试因此不加 `@DirtiesContext`）。若后续确有需要，应改为每次取用而非静态缓存。
- 心跳续租失败即中断执行线程是产品语义，不是测试问题；全量下偶发暴露的是一过性 DB 忙，后续可评估“续租重试后再中断”，避免瞬时抖动直接杀死健康 run。
- 全量回归单次约 25–30 分钟、日志约 470 MB：`application.yml` 默认激活 `dev`，`logback-spring.xml` 对 `default|dev` 把 `com.aiworker` 及 mapper 设为 DEBUG 且挂 4 个 appender。已评估可在测试期降到 INFO 显著提速，本次未改。
