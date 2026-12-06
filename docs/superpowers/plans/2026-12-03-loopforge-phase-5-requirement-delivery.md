# Phase 5：需求与多仓库交付 实施计划

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [x]`) syntax for tracking.

**Goal:** 建立“需求 → 多仓库交付 → PR/MR → 合入完成”的闭环：一个需求可绑定多个仓库交付，所有 MR 合入后需求自动完成；GitHub Issue 重复导入不产生重复需求；需求与对话可关联；`mr` 质量门禁读取真实交付状态。

**Architecture:** 新增需求聚合域（`com.aiworker.requirement`）：`RequirementEntity`（workspace 隔离 + owner）、`RequirementIssueLinkEntity`（外部 Issue 唯一键幂等）、`RequirementDeliveryEntity`（每仓库一条交付，含分支/PR/合入状态/关联 run）。交付创建复用既有 `PullRequestProvider`（扩展 `status()`），状态同步由 `RequirementDeliveryService` 驱动，全部 merged 时原子完成需求。`mr` 门禁通过 `RunDeliveryPort` 查询 run 关联交付是否全部合入。跨租户按 not-found 语义，写操作要求 owner 或全局管理员。

**Tech Stack:** Java 21、Spring Boot 3.5、MyBatis-Plus、Flyway（H2/MySQL/Kingbase）、JUnit 5 + Mockito、`@SpringBootTest(webEnvironment=NONE)` + H2。

**Spec:** `docs/superpowers/specs/2026-12-02-loopforge-full-alignment-design.md`（5.5 需求与交付、Phase 5）

## Global Constraints

- 不修改已应用迁移；本阶段新增 `V214`（需求 + Issue 关联）与 `V215`（交付），三库同构。
- 不提交代码；`.qoder/` 保持未跟踪。
- Maven 串行构建；构建期间不改源码。验证命令显式 `JAVA_HOME="/d/Software Install Package/Java/jdk-21"`，禁止 `-q`/管道吞掉失败，必须看真实 `MVN_EXIT`。
- 所有需求/交付查询必须带 `workspaceId`；跨租户返回 not-found，错误信息带实际 id。
- 写接口（创建交付、同步、取消、关联对话）要求 owner 或全局管理员；读接口任意已登录用户。人类成员角色细化属于 Phase 6，本阶段不新增成员表。
- 不新增 Redis/Kafka/ES；外部平台调用沿用 JDK HttpClient + 超时，token 只走请求头，不落日志。
- 新能力默认不改变既有行为：`mr` 门禁仅在显式配置 `mode=mr` 时生效。

## 文件结构

- 迁移：`aiworker-server/src/main/resources/db/migration/{h2,mysql,kingbase}/V214__requirement_delivery.sql`、`V215__requirement_delivery_pr.sql`
- 域模型：`aiworker-server/src/main/java/com/aiworker/requirement/model/*Entity.java`
- 仓储：`.../requirement/repository/*Mapper.java`
- 服务：`.../requirement/RequirementService.java`、`.../requirement/RequirementDeliveryService.java`、`.../requirement/RequirementActor.java`
- 控制器：`.../requirement/controller/RequirementController.java`
- PR 扩展：`.../codeproject/pr/PullRequestStatus.java`、三个 provider 实现 `status()`、`PrHttp.getJson`
- MR 门禁：`.../workflow/quality/RunDeliveryPort.java`、`QualityGateEvaluator` 接入
- 测试：`.../requirement/RequirementServiceTest.java`、`.../requirement/RequirementDeliveryServiceTest.java`、`.../requirement/RequirementAcceptanceTest.java`、`.../workflow/quality/QualityGateMrModeTest.java`

---

### Task 5.1：需求聚合与 Issue 幂等导入

**Files:**
- Create: `aiworker-server/src/main/resources/db/migration/h2/V214__requirement_delivery.sql`
- Create: `aiworker-server/src/main/resources/db/migration/mysql/V214__requirement_delivery.sql`
- Create: `aiworker-server/src/main/resources/db/migration/kingbase/V214__requirement_delivery.sql`
- Create: `.../requirement/model/RequirementEntity.java`
- Create: `.../requirement/model/RequirementIssueLinkEntity.java`
- Create: `.../requirement/repository/RequirementMapper.java`
- Create: `.../requirement/repository/RequirementIssueLinkMapper.java`
- Create: `.../requirement/RequirementService.java`
- Test: `.../requirement/RequirementServiceTest.java`

**Interfaces:**
- Produces:
  - `RequirementEntity create(long workspaceId, Long ownerId, RequirementDraft draft)`
  - `RequirementEntity importIssue(long workspaceId, IssueImport issue)`
  - `RequirementEntity require(long workspaceId, long requirementId)`
  - `void requireManage(RequirementEntity requirement, Long actorId, boolean admin)`
  - `RequirementEntity linkConversation(long workspaceId, long requirementId, long conversationId)`
  - `List<RequirementEntity> list(long workspaceId, String status)`
  - records `RequirementDraft(title, description, projectId, source, conversationId, workflowId)`、`IssueImport(source, externalId, url, title, description, ownerId)`

- [x] **Step 1：写迁移（三库）**

H2：

```sql
CREATE TABLE aiworker_requirement (
    id BIGINT NOT NULL PRIMARY KEY,
    workspace_id BIGINT NOT NULL,
    project_id BIGINT,
    title VARCHAR(256) NOT NULL,
    description VARCHAR(4000),
    source VARCHAR(32) NOT NULL,
    status VARCHAR(24) NOT NULL,
    owner_id BIGINT,
    conversation_id BIGINT,
    workflow_id BIGINT,
    completed_at TIMESTAMP WITH TIME ZONE,
    create_time TIMESTAMP WITH TIME ZONE NOT NULL,
    update_time TIMESTAMP WITH TIME ZONE NOT NULL,
    deleted INTEGER NOT NULL DEFAULT 0
);
CREATE INDEX idx_requirement_ws_status ON aiworker_requirement (workspace_id, status, deleted);
CREATE INDEX idx_requirement_ws_updated ON aiworker_requirement (workspace_id, update_time);

CREATE TABLE aiworker_requirement_issue_link (
    id BIGINT NOT NULL PRIMARY KEY,
    workspace_id BIGINT NOT NULL,
    requirement_id BIGINT NOT NULL,
    source VARCHAR(32) NOT NULL,
    external_id VARCHAR(128) NOT NULL,
    external_url VARCHAR(1024),
    sync_status VARCHAR(24) NOT NULL,
    last_synced_at TIMESTAMP WITH TIME ZONE,
    create_time TIMESTAMP WITH TIME ZONE NOT NULL,
    update_time TIMESTAMP WITH TIME ZONE NOT NULL
);
CREATE UNIQUE INDEX uk_requirement_issue_external
    ON aiworker_requirement_issue_link (workspace_id, source, external_id);
CREATE INDEX idx_requirement_issue_req ON aiworker_requirement_issue_link (requirement_id);
```

MySQL 差异：`description TEXT`、时间列 `DATETIME(6)`、`deleted INT NOT NULL DEFAULT 0`，表尾 `ENGINE=InnoDB`。
Kingbase 与 H2 相同（`TEXT` 替代 `VARCHAR(4000)`）。

- [x] **Step 2：写实体与 Mapper**

`RequirementEntity`：`@TableName("aiworker_requirement")`、`@TableId(type = IdType.ASSIGN_ID)`，字段与迁移一致，时间用 `Instant`，`deleted` 用 `Integer`。
`RequirementIssueLinkEntity` 同理，`@TableName("aiworker_requirement_issue_link")`。
Mapper 均为 `extends BaseMapper<T> + @Mapper`。

- [x] **Step 3：写失败测试**

```java
@SpringBootTest(classes = aiworkerApplication.class, webEnvironment = SpringBootTest.WebEnvironment.NONE)
@TestPropertySource(properties = {
        "spring.datasource.url=jdbc:h2:mem:req_${random.uuid};MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
        "spring.ai.dashscope.api-key=test-key", "spring.main.web-application-type=none",
        "aiworker.workflow.trigger.async-dispatch=false"
})
class RequirementServiceTest {

    @Autowired RequirementService requirements;
    @Autowired RequirementIssueLinkMapper links;

    @Test
    void importIssueIsIdempotentPerWorkspaceAndSource() {
        var first = requirements.importIssue(99L,
                new RequirementService.IssueImport("github", "octo/repo#42", "https://x/42", "Fix", "body", 7L));
        var second = requirements.importIssue(99L,
                new RequirementService.IssueImport("github", "octo/repo#42", "https://x/42", "Fix", "body", 7L));

        assertEquals(first.getId(), second.getId());
        assertEquals(1, links.selectCount(new LambdaQueryWrapper<RequirementIssueLinkEntity>()
                .eq(RequirementIssueLinkEntity::getWorkspaceId, 99L)
                .eq(RequirementIssueLinkEntity::getExternalId, "octo/repo#42")));
        assertEquals("open", first.getStatus());
        assertEquals("github_issue", first.getSource());
    }

    @Test
    void sameExternalIdInAnotherWorkspaceIsIndependent() {
        var a = requirements.importIssue(99L, new RequirementService.IssueImport(
                "github", "octo/repo#7", null, "A", null, null));
        var b = requirements.importIssue(100L, new RequirementService.IssueImport(
                "github", "octo/repo#7", null, "B", null, null));
        assertNotEquals(a.getId(), b.getId());
    }

    @Test
    void crossWorkspaceRequirementIsNotFoundWithIds() {
        var created = requirements.create(99L, 7L,
                new RequirementService.RequirementDraft("T", null, null, "manual", null, null));
        var error = assertThrows(aiworkerException.class, () -> requirements.require(100L, created.getId()));
        assertTrue(error.getMessage().contains("requirementId=" + created.getId()));
        assertTrue(error.getMessage().contains("workspaceId=100"));
    }

    @Test
    void onlyOwnerOrAdminCanManage() {
        var created = requirements.create(99L, 7L,
                new RequirementService.RequirementDraft("T", null, null, "manual", null, null));
        assertThrows(aiworkerException.class, () -> requirements.requireManage(created, 8L, false));
        requirements.requireManage(created, 7L, false);
        requirements.requireManage(created, 8L, true);
    }

    @Test
    void linkConversationRecordsIdAndRejectsConflictingLink() {
        var created = requirements.create(99L, 7L,
                new RequirementService.RequirementDraft("T", null, null, "conversation", null, null));
        var linked = requirements.linkConversation(99L, created.getId(), 500L);
        assertEquals(500L, linked.getConversationId());
        var error = assertThrows(aiworkerException.class,
                () -> requirements.linkConversation(99L, created.getId(), 501L));
        assertTrue(error.getMessage().contains("conversationId=501"));
    }
}
```

- [x] **Step 4：运行确认失败**

Run: `JAVA_HOME="/d/Software Install Package/Java/jdk-21" mvn -pl aiworker-server -Dtest=RequirementServiceTest test -B`
Expected: RED（类/方法不存在）。

- [x] **Step 5：最小实现**

`RequirementService` 关键点：

```java
private static final Set<String> SOURCES = Set.of("manual", "github_issue", "conversation");
private static final Set<String> STATUSES = Set.of("open", "delivering", "completed", "cancelled");

@Transactional
public RequirementEntity importIssue(long workspaceId, IssueImport issue) {
    String source = normalize(issue.source());
    if (!"github".equals(source) && !"gitlab".equals(source) && !"github_issue".equals(source)) {
        throw new aiworkerException("unsupported issue source: source=" + issue.source());
    }
    if (issue.externalId() == null || issue.externalId().isBlank()) {
        throw new aiworkerException("issue externalId is required: source=" + source
                + ", workspaceId=" + workspaceId);
    }
    RequirementIssueLinkEntity existing = links.selectOne(new LambdaQueryWrapper<RequirementIssueLinkEntity>()
            .eq(RequirementIssueLinkEntity::getWorkspaceId, workspaceId)
            .eq(RequirementIssueLinkEntity::getSource, source)
            .eq(RequirementIssueLinkEntity::getExternalId, issue.externalId()));
    if (existing != null) return require(workspaceId, existing.getRequirementId());

    RequirementEntity requirement = new RequirementEntity();
    requirement.setWorkspaceId(workspaceId);
    requirement.setTitle(requireText(issue.title(), "issue title", workspaceId));
    requirement.setDescription(issue.description());
    requirement.setSource("github_issue");
    requirement.setStatus("open");
    requirement.setOwnerId(issue.ownerId());
    requirement.setCreateTime(Instant.now());
    requirement.setUpdateTime(Instant.now());
    requirement.setDeleted(0);
    requirements.insert(requirement);

    RequirementIssueLinkEntity link = new RequirementIssueLinkEntity();
    link.setWorkspaceId(workspaceId);
    link.setRequirementId(requirement.getId());
    link.setSource(source);
    link.setExternalId(issue.externalId());
    link.setExternalUrl(issue.url());
    link.setSyncStatus("imported");
    link.setLastSyncedAt(Instant.now());
    link.setCreateTime(Instant.now());
    link.setUpdateTime(Instant.now());
    try {
        this.links.insert(link);
    } catch (DuplicateKeyException race) {
        RequirementIssueLinkEntity winner = this.links.selectOne(/* 同三元组 */);
        return require(workspaceId, winner.getRequirementId());
    }
    return requirement;
}
```

其余方法按 Interfaces 实现；`require` 抛 `new aiworkerException("requirement not found: requirementId=" + id + ", workspaceId=" + ws)`；`requireManage` 对非 owner 且非 admin 抛 `new aiworkerException(403, "not requirement owner: requirementId=... , ownerId=..., actorId=...")`；`linkConversation` 冲突信息含新 conversationId。

- [x] **Step 6：验证**

Run: `JAVA_HOME="/d/Software Install Package/Java/jdk-21" mvn -pl aiworker-server -Dtest=RequirementServiceTest test -B`
Expected: 0 failures，0 errors，`MVN_EXIT=0`。

**执行记录（2026-12-03）：** 先写测试并确认真实 RED（`RequirementService` 不存在，编译失败，`MVN_EXIT=1`）；实现后 `RequirementServiceTest` 7/7 通过，`MVN_EXIT=0`。V214 三库迁移随 H2 测试上下文实际执行成功。

---

### Task 5.2：多仓库交付、PR 创建与合入跟踪

**Files:**
- Create: `.../db/migration/{h2,mysql,kingbase}/V215__requirement_delivery_pr.sql`
- Create: `.../requirement/model/RequirementDeliveryEntity.java`
- Create: `.../requirement/repository/RequirementDeliveryMapper.java`
- Create: `.../requirement/RequirementDeliveryService.java`
- Modify: `.../codeproject/pr/PullRequestProvider.java`（新增 `status`）
- Create: `.../codeproject/pr/PullRequestStatus.java`
- Modify: `.../codeproject/pr/{GitHub,GitLab,Gitea}PullRequestProvider.java`、`PrHttp.java`（`getJson`）
- Test: `.../requirement/RequirementDeliveryServiceTest.java`
- Test: `.../codeproject/pr/GitHubPullRequestProviderStatusTest.java`

**Interfaces:**
- Consumes: `CodeProjectMapper`、`PullRequestProviderFactory`、`RequirementService`
- Produces:
  - `RequirementDeliveryEntity open(long workspaceId, long requirementId, DeliveryRequest request, Long actorId, boolean admin)`
  - `SyncResult sync(long workspaceId, long requirementId)`
  - `List<DeliveryState> deliveriesForRun(long workspaceId, long runId)`
  - record `DeliveryRequest(projectId, sourceBranch, targetBranch, title, description, workflowRunId)`
  - record `SyncResult(int total, int merged, int failed, String requirementStatus)`
  - `PullRequestStatus status(CodeProjectEntity project, int number, String token)`

- [x] **Step 1：写迁移 V215（三库）**

H2：

```sql
CREATE TABLE aiworker_requirement_delivery (
    id BIGINT NOT NULL PRIMARY KEY,
    workspace_id BIGINT NOT NULL,
    requirement_id BIGINT NOT NULL,
    project_id BIGINT NOT NULL,
    repo_url VARCHAR(1024),
    provider VARCHAR(32) NOT NULL,
    provider_project_ref VARCHAR(512),
    source_branch VARCHAR(256) NOT NULL,
    target_branch VARCHAR(256) NOT NULL,
    pr_number INTEGER,
    pr_url VARCHAR(1024),
    state VARCHAR(24) NOT NULL,
    merged_at TIMESTAMP WITH TIME ZONE,
    workflow_run_id BIGINT,
    last_synced_at TIMESTAMP WITH TIME ZONE,
    create_time TIMESTAMP WITH TIME ZONE NOT NULL,
    update_time TIMESTAMP WITH TIME ZONE NOT NULL
);
CREATE UNIQUE INDEX uk_requirement_delivery_repo
    ON aiworker_requirement_delivery (requirement_id, project_id);
CREATE INDEX idx_requirement_delivery_run
    ON aiworker_requirement_delivery (workspace_id, workflow_run_id);
```

MySQL：时间列 `DATETIME(6)`、`pr_number INT`，表尾 `ENGINE=InnoDB`。Kingbase 与 H2 相同。

- [x] **Step 2：扩展 PR provider**

`PullRequestStatus`：

```java
public record PullRequestStatus(String state, boolean merged, String mergeCommit,
                                String webUrl, String error) {
    public static PullRequestStatus ok(String state, boolean merged, String mergeCommit, String webUrl) {
        return new PullRequestStatus(state, merged, mergeCommit, webUrl, null);
    }
    public static PullRequestStatus failed(String error) {
        return new PullRequestStatus("unknown", false, null, null, error);
    }
}
```

`PullRequestProvider` 增加：

```java
PullRequestStatus status(CodeProjectEntity project, int number, String token);
```

`PrHttp` 增加 `getJson(URI, Map<String,String> headers)`，与 `postJson` 同样的超时/错误处理。

GitHub：`GET {base}/repos/{ref}/pulls/{number}`，头 `Authorization: Bearer`、`Accept: application/vnd.github+json`；解析 `state`、`merged`、`merge_commit_sha`、`html_url`。
GitLab：`GET {base}/api/v4/projects/{encoded}/merge_requests/{number}`，头 `PRIVATE-TOKEN`；`state`（opened/merged/closed）、`merged_at != null`、`sha`、`web_url`。
Gitea：`GET {base}/api/v1/repos/{ref}/pulls/{number}`，头 `Authorization: token`；`state` + `merged`、`merged_at`、`html_url`。
非 2xx / 网络错误返回 `PullRequestStatus.failed(...)`，错误含平台状态码。

- [x] **Step 3：写失败测试（服务）**

`RequirementDeliveryServiceTest`：`@SpringBootTest` + H2；`@Import(StubPrConfig.class)` 注册 `@Bean @Primary PullRequestProvider stub`（`name()="stub"`，`create` 递增编号并返回 `https://stub/pr/{n}`，`status` 读内部 map，可 `merge(n)`）。

```java
@Test
void opensOneDeliveryPerRepositoryAndMarksRequirementDelivering() {
    var requirement = requirements.create(99L, 7L,
            new RequirementService.RequirementDraft("Ship", null, null, "manual", null, null));
    createProject(1L, "git-a", "stub", "org/a");
    createProject(2L, "git-b", "stub", "org/b");

    deliveryService.open(99L, requirement.getId(),
            new RequirementDeliveryService.DeliveryRequest(1L, "feat/x", "main", "A", null, 11L), 7L, false);
    deliveryService.open(99L, requirement.getId(),
            new RequirementDeliveryService.DeliveryRequest(2L, "feat/x", "main", "B", null, 11L), 7L, false);

    assertEquals(2, deliveryService.list(99L, requirement.getId()).size());
    assertEquals("delivering", requirements.require(99L, requirement.getId()).getStatus());
}

@Test
void requirementCompletesOnlyAfterEveryDeliveryMerged() {
    // 建两条交付；stub.merge(first)
    var afterFirst = deliveryService.sync(99L, requirement.getId());
    assertEquals("delivering", afterFirst.requirementStatus());
    stub.merge(secondNumber);
    var afterSecond = deliveryService.sync(99L, requirement.getId());
    assertEquals("completed", afterSecond.requirementStatus());
    assertNotNull(requirements.require(99L, requirement.getId()).getCompletedAt());
}

@Test
void duplicateDeliveryForSameProjectFailsActionably() {
    var error = assertThrows(aiworkerException.class, () -> /* 第二次同 projectId open */);
    assertTrue(error.getMessage().contains("requirementId=" + requirement.getId()));
    assertTrue(error.getMessage().contains("projectId=1"));
}

@Test
void prCreationFailureDoesNotPersistDelivery() {
    stub.failNext("boom");
    assertThrows(aiworkerException.class, () -> deliveryService.open(...));
    assertTrue(deliveryService.list(99L, requirement.getId()).isEmpty());
}
```

`GitHubPullRequestProviderStatusTest`：用 JDK `com.sun.net.httpserver.HttpServer` 监听随机端口，`providerApiBase=http://127.0.0.1:{port}`，断言请求路径 `/repos/octo/repo/pulls/12`、`Authorization` 头存在、解析 `merged=true`。

- [x] **Step 4：运行确认失败**

Run: `JAVA_HOME="/d/Software Install Package/Java/jdk-21" mvn -pl aiworker-server -Dtest=RequirementDeliveryServiceTest,GitHubPullRequestProviderStatusTest test -B`
Expected: RED。

- [x] **Step 5：最小实现**

`open`：`require` + `requireManage`；需求已 completed/cancelled → 拒绝；项目不存在/已删除 → 可读错误；provider 不支持 → 可读错误；同 (requirement, project) 已存在 → 错误含 deliveryId；调用 `provider.create`；失败抛错且不落库；成功插入 `state=open`；需求 `open → delivering`。
`sync`：遍历交付，`pr_number` 非空且未 merged 时调 `status`；成功则更新 `state/merged_at/last_synced_at`；失败计数；最后若 `total>0 && merged==total && requirement.status != cancelled` → `completed + completedAt`；返回 `SyncResult`。
token 统一 `System.getenv("AIWORKER_PR_TOKEN")`。

- [x] **Step 6：验证**

Run: `JAVA_HOME="/d/Software Install Package/Java/jdk-21" mvn -pl aiworker-server -Dtest=RequirementDeliveryServiceTest,GitHubPullRequestProviderStatusTest test -B`
Expected: `MVN_EXIT=0`。

**执行记录（2026-12-03）：** RED 为 `RequirementDeliveryService` 缺失编译失败；实现后两测 7/7（交付服务 5 + GitHub 状态 2），`MVN_EXIT=0`。V215 由 H2 测试上下文实际执行。

---

### Task 5.3：需求 REST API、对话关联与需求级权限

**Files:**
- Create: `.../requirement/RequirementActor.java`
- Create: `.../requirement/controller/RequirementController.java`
- Test: `.../requirement/controller/RequirementControllerTest.java`

**Interfaces:**
- Consumes: `RequirementService`、`RequirementDeliveryService`、`AgentScopeGuard.currentUser()`
- Produces endpoints（均以 `X-Workspace-Id` 解析，`WorkspaceDefaults.orDefault`）：
  - `POST /api/v1/requirements`（member）
  - `GET /api/v1/requirements?status=`（viewer）
  - `GET /api/v1/requirements/{id}`（viewer）
  - `POST /api/v1/requirements/{id}/conversation`（member）
  - `POST /api/v1/requirements/{id}/deliveries`（member）
  - `GET /api/v1/requirements/{id}/deliveries`（viewer）
  - `POST /api/v1/requirements/{id}/deliveries/sync`（member）
  - `POST /api/v1/requirements/imports/github`（member）

- [x] **Step 1：写失败测试**

```java
@Test
void createPassesActorAndWorkspaceToService() {
    UserEntity user = new UserEntity(); user.setId(7L); user.setRole("user");
    when(guard.currentUser()).thenReturn(user);
    when(service.create(eq(99L), eq(7L), any())).thenReturn(requirement(1L, 99L, 7L));

    var response = controller.create(new RequirementController.CreateBody(
            "T", null, null, null, null), 99L);

    assertEquals(0, response.getCode());
    assertEquals(1L, response.getData().getId());
}

@Test
void crossWorkspaceGetIsNotFound() {
    when(service.require(100L, 1L))
            .thenThrow(new aiworkerException("requirement not found: requirementId=1, workspaceId=100"));
    assertThrows(aiworkerException.class, () -> controller.get(1L, 100L));
}

@Test
void nonOwnerMutationIsForbidden() {
    when(guard.currentUser()).thenReturn(user(8L));
    doThrow(new aiworkerException(403, "not requirement owner: requirementId=1, ownerId=7, actorId=8"))
            .when(service).requireManage(any(), eq(8L), eq(false));
    assertThrows(aiworkerException.class, () -> controller.cancel(1L, 99L));
}
```

- [x] **Step 2：运行确认失败**

Run: `JAVA_HOME="/d/Software Install Package/Java/jdk-21" mvn -pl aiworker-server -Dtest=RequirementControllerTest test -B`
Expected: RED。

- [x] **Step 3：最小实现**

- `RequirementActor`：`record(Long userId, boolean admin)`，`static from(UserEntity)`（`admin` = `"admin".equalsIgnoreCase(user.role())`）。
- 控制器 `@RestController @RequestMapping("/api/v1/requirements")`，读接口 `@RequireWorkspaceRole("viewer")`，写接口 `"member"`；每个写方法先 `requirements.requireManage(requirements.require(ws, id), actor.userId(), actor.admin())`。
- 返回 `R<T>`；创建时 owner 取当前用户 id；导入 Issue owner 也取当前用户；未登录匿名（测试/内部）actor 为 null。
- 请求体 record：`CreateBody(title, description, projectId, conversationId, workflowId)`、`DeliveryBody(projectId, sourceBranch, targetBranch, title, description, workflowRunId)`、`IssueBody(source, externalId, url, title, description)`。

- [x] **Step 4：验证**

Run: `JAVA_HOME="/d/Software Install Package/Java/jdk-21" mvn -pl aiworker-server -Dtest=RequirementControllerTest test -B`
Expected: `MVN_EXIT=0`。

**执行记录（2026-12-03）：** `RequirementControllerTest` 5/5（创建带 actor/workspace、跨租户 not-found、非 owner 403、admin 放行、Issue 导入归属当前用户），`MVN_EXIT=0`。补充说明：成功码按项目既有约定断言 `R.code=200`（计划草案写的 0 与 `ResultCode.SUCCESS=200` 不一致，以代码为准）。取消接口按 Global Constraints 补为 `POST /{id}/cancel`。

---

### Task 5.4：`mr` 质量门禁接入真实交付状态

**Files:**
- Create: `.../workflow/quality/RunDeliveryPort.java`
- Modify: `.../workflow/quality/QualityGateEvaluator.java`
- Modify: `.../requirement/RequirementDeliveryService.java`（实现 `RunDeliveryPort`）
- Test: `.../workflow/quality/QualityGateMrModeTest.java`

**Interfaces:**
- `RunDeliveryPort.deliveriesForRun(long workspaceId, long runId) -> List<DeliveryState>`
- `record DeliveryState(long deliveryId, String provider, Integer prNumber, String state, boolean merged)`

- [x] **Step 1：写失败测试**

```java
@Test
void mrGatePassesWhenEveryRunDeliveryIsMerged() {
    when(deliveries.deliveriesForRun(99L, 1L)).thenReturn(List.of(
            new RunDeliveryPort.DeliveryState(1L, "github", 10, "merged", true)));
    GateDecision decision = evaluator.evaluate(lease(99L, 1L), step, "before_publish");
    assertFalse(decision.blocked());
}

@Test
void mrGateBlocksWithoutLinkedDeliveryAndNamesRun() {
    when(deliveries.deliveriesForRun(99L, 1L)).thenReturn(List.of());
    GateDecision decision = evaluator.evaluate(lease(99L, 1L), step, "before_publish");
    assertTrue(decision.blocked());
    assertTrue(decision.message().contains("runId=1"));
    assertTrue(decision.message().contains("gate=mr-gate"));
}

@Test
void mrGateBlocksWhileAnyDeliveryIsOpen() {
    when(deliveries.deliveriesForRun(99L, 1L)).thenReturn(List.of(
            new RunDeliveryPort.DeliveryState(1L, "github", 10, "merged", true),
            new RunDeliveryPort.DeliveryState(2L, "github", 11, "open", false)));
    GateDecision decision = evaluator.evaluate(lease(99L, 1L), step, "before_publish");
    assertTrue(decision.blocked());
    assertTrue(decision.message().contains("open=1"));
}
```

- [x] **Step 2：运行确认失败**

Run: `JAVA_HOME="/d/Software Install Package/Java/jdk-21" mvn -pl aiworker-server -Dtest=QualityGateMrModeTest test -B`
Expected: RED（`mr` 仍是 Phase 5 stub）。

- [x] **Step 3：最小实现**

- `QualityGateEvaluator` 增加 6 参构造器（保留旧 5 参委托），字段 `Supplier<RunDeliveryPort> deliveries`；`@Autowired` 用 `ObjectProvider<RunDeliveryPort>`。
- `mr` 分支：

```java
List<RunDeliveryPort.DeliveryState> linked = deliveries.get().deliveriesForRun(
        lease.workspaceId(), lease.runId());
if (linked.isEmpty()) {
    String message = "mr gate requires a linked delivery: runId=" + lease.runId()
            + ", gate=" + gate.getName();
    record(lease, step, stage, gate, "gate_failed", Map.of("reason", message), null);
    return blocked(gate, false, message);
}
long open = linked.stream().filter(d -> !d.merged()).count();
if (open > 0) {
    String message = "mr gate waiting for merged deliveries: runId=" + lease.runId()
            + ", open=" + open + ", gate=" + gate.getName();
    record(lease, step, stage, gate, "gate_failed", Map.of("reason", message), null);
    return blocked(gate, false, message);
}
record(lease, step, stage, gate, "gate_passed", Map.of("deliveries", linked.size()), null);
```

`RequirementDeliveryService implements RunDeliveryPort`，按 `(workspace_id, workflow_run_id)` 查询并映射。

- [x] **Step 4：验证**

Run: `JAVA_HOME="/d/Software Install Package/Java/jdk-21" mvn -pl aiworker-server -Dtest=QualityGateMrModeTest,QualityGateEvaluatorTest test -B`
Expected: `MVN_EXIT=0`，旧门禁用例不回归。

**执行记录（2026-12-03）：** RED 为 `RunDeliveryPort` 缺失编译失败；实现后 11/11（mr 4 + 旧门禁 7），`MVN_EXIT=0`。`QualityGateEvaluator` 保留旧 5 参构造器（委托新 6 参），`mr` 模式在无交付端口时 fail-closed。

---

### Task 5.5：端到端验收、文档与全量回归

**Files:**
- Test: `.../requirement/RequirementAcceptanceTest.java`
- Modify: 本文件、`docs/superpowers/plans/2026-12-02-loopforge-full-alignment-plan.md`

- [x] **Step 1：写验收测试**

单类覆盖三条验收：
1. 一个需求两条交付（两个项目），仅一条 merged 时仍 `delivering`，两条都 merged 后 `completed`。
2. 同一 GitHub Issue 导入两次 → 返回同一 requirement，link 表仅 1 行。
3. 交付携带 `workflowRunId`，`deliveriesForRun` 返回该 run 的交付；merged 后 `mr` 门禁通过（复用 stub provider）。

- [x] **Step 2：运行验收**

Run: `JAVA_HOME="/d/Software Install Package/Java/jdk-21" mvn -pl aiworker-server -Dtest=RequirementAcceptanceTest,RequirementServiceTest,RequirementDeliveryServiceTest,RequirementControllerTest,QualityGateMrModeTest test -B`
Expected: `MVN_EXIT=0`。

- [x] **Step 3：全量回归**

Run: `JAVA_HOME="/d/Software Install Package/Java/jdk-21" mvn -pl aiworker-server test -B`
Expected: 0 failures，0 errors，真实 `MVN_EXIT=0`。

- [x] **Step 4：更新记录**

- 本文件勾选任务并记录真实用例数/退出码。
- Master Roadmap 实施状态表 Phase 5 → 已完成。
- 明确记录：GitHub Issue 远程回写（评论/状态同步到平台）在无 issue webhook 来源前不做，本地 `sync_status` 已随需求完成推进；远程回写列入 Phase 10 通知/工作台范围。

执行记录：
- 验收测试 `RequirementAcceptanceTest` 3/3 通过（多仓库交付完成、Issue 重复导入单需求、merged 后 `mr` 门禁放行）。
- 聚焦 Phase 5 套件（Acceptance + Service + DeliveryService + Controller + MrMode）33/33 通过，真实 `MVN_EXIT=0`。
- 全量 `mvn -pl aiworker-server test -B`：`Tests run: 5076, Failures: 0, Errors: 0, Skipped: 69`，`BUILD SUCCESS`，真实 `MVN_EXIT=0`（Phase 4 基线 5050，本阶段新增 26 用例）。
- GitHub Issue 远程回写未实现（当前无 issue webhook 来源），已在 Step 4 记录并归入 Phase 10；本地 `aiworker_requirement_issue_link.sync_status` 已随需求完成推进。
- 未提交、未推送。

---

## Phase 5 验收门禁

- [x] 一个需求可交付多仓库（每仓库一条 delivery，唯一 `(requirement_id, project_id)`）。
- [x] 仅当全部 delivery `merged` 时需求才 `completed`；任一 open/closed 保持 `delivering`。
- [x] GitHub Issue 同 `(workspace, source, external_id)` 重复导入返回同一需求，link 唯一。
- [x] 需求/交付接口跨 workspace 返回 not-found 且消息含实际 id；写操作要求 owner 或 admin。
- [x] `mr` 门禁读取 run 关联交付：无关联/未全合入 → 阻断并给可执行信息；全合入 → 通过。
- [x] 对话可关联需求（`conversation_id` 首次绑定，冲突拒绝）。
- [x] 全量 `mvn -pl aiworker-server test` 真实退出码 0；未提交。

## 自检清单

- 每个 Task 有失败测试、真实命令、预期失败原因、最小实现；无 TBD/TODO。
- 新迁移 V214/V215 提供 H2/MySQL/Kingbase；未修改已应用迁移。
- 所有查询带 workspaceId；跨租户 not-found。
- token 只走请求头；错误消息不包含 token。
- 不改前端；`mr` 门禁仅在显式 `mode=mr` 时生效。
