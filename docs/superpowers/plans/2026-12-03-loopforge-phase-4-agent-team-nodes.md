# Phase 4：Agent Team 工作流节点 实施计划

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 让 `team` 节点在 DAG 中具备与 agent 节点一致的产物审计能力，并以端到端集成测试证明：Team 节点可重试且无重复副作用、超时/失败会级联取消未完成任务、结果可审计，同时不破坏现有团队关系边界。

**Architecture:** 复用已存在的 `StepMode.Team(teamId)` + `NodeKind.TEAM` + `TeamWorkflowAdapter` + `TeamWorkflowPort`。`DefaultTeamWorkflowPort` 已实现：按团队成员（排除 lead）创建 `TeamTask`、`requestDispatch`、轮询到终态、按 agent 汇总结果、超时/异常时 `cancelTask + interruptRun`。本阶段只补齐两处缺口：① team 节点输出写入 `PayloadStore`（当前返回 `null` payloadUri，与 agent 节点不一致，破坏产物统一审计）；② 缺少 DAG 端到端验收（成功 / 重试 / 超时失败 / 审计事件）。

**Tech Stack:** Java 21、Spring Boot 3.5、MyBatis-Plus、JUnit 5 + Mockito、`@SpringBootTest(webEnvironment=NONE)` + H2。

**Spec:** `docs/superpowers/specs/2026-12-02-loopforge-full-alignment-design.md`（Phase 4 章节）

## Global Constraints

- 不新增迁移；不修改已应用迁移（沿用 V213 及更早）。
- 不提交代码；`.qoder/` 保持未跟踪。
- Maven 串行构建；构建期间不改源码。所有验证命令显式 `JAVA_HOME="/d/Software Install Package/Java/jdk-21"`，禁止 `-q`/管道吞掉失败，必须看真实 `MVN_EXIT`。
- 所有 team/agent 查询必须带 `workspaceId`；跨租户按 not-found 处理。
- 保持现有团队关系边界：任务只能派给同团队成员，lead 不执行任务（`TeamTaskService.createTask` 已强制，不得放宽）。
- Team 节点失败/超时必须取消已创建且未终结的任务（无孤儿）。

---

### Task 1：Team 节点输出落库（产物审计对齐）

**Files:**
- Modify: `aiworker-server/src/main/java/com/aiworker/workflow/runtime/TeamWorkflowAdapter.java`
- Test: `aiworker-server/src/test/java/com/aiworker/workflow/runtime/TeamWorkflowAdapterTest.java`（新建）
- Modify（构造器适配）: `aiworker-server/src/test/java/com/aiworker/workflow/runtime/DagNodeAdapterRegistryTest.java`

**Interfaces:**
- Consumes: `PayloadStore.storeString(long workspaceId, String body, String contentType) -> String payloadUri`
- Produces: `StepResult.succeeded(payloadUri, "text", result.content(), "team completed")`

- [x] **Step 1：写失败测试**

新建 `TeamWorkflowAdapterTest`：

```java
class TeamWorkflowAdapterTest {

    private final PayloadStore payloads = mock(PayloadStore.class);
    private final TeamWorkflowPort port = mock(TeamWorkflowPort.class);
    private final TeamWorkflowAdapter adapter = new TeamWorkflowAdapter(port, payloads);

    @Test
    void teamResultIsPersistedAsPayload() {
        when(port.run(eq(7L), eq(99L), eq("build"), eq("11"), anyInt(), any()))
                .thenReturn(new TeamNodeResult("aggregated", Map.of("taskCount", 2)));
        when(payloads.storeString(99L, "aggregated", "text/plain")).thenReturn("mwf://99/team-payload");
        WorkflowStep step = new WorkflowStep("team-node", null, null, "build",
                new StepMode.Team(7L), 30, null, "result", "text", null, 1, 0,
                null, NodeKind.TEAM, null);
        WorkflowRunContext context = new WorkflowRunContext(11L, 99L, 2L, 3L, Map.of());
        DagExecution execution = new DagExecution(new WorkflowLease(11L, 99L, "owner", 1,
                Instant.parse("2026-12-02T00:00:30Z")), 1, 0, "key", "team-node");

        StepResult result = adapter.execute(step, context, execution);

        assertEquals(StepResult.State.SUCCEEDED, result.state());
        assertEquals("mwf://99/team-payload", result.outputPayloadUri());
        assertEquals("aggregated", result.outputValue());
        verify(payloads).storeString(99L, "aggregated", "text/plain");
    }

    @Test
    void teamFailureDoesNotStorePayload() {
        when(port.run(anyLong(), anyLong(), anyString(), anyString(), anyInt(), any()))
                .thenThrow(new IllegalStateException("team node timed out: teamId=7"));
        WorkflowStep step = new WorkflowStep("team-node", null, null, "build",
                new StepMode.Team(7L), 30, null, "result", "text", null, 1, 0,
                null, NodeKind.TEAM, null);

        StepResult result = adapter.execute(step, new WorkflowRunContext(11L, 99L, 2L, 3L, Map.of()),
                new DagExecution(new WorkflowLease(11L, 99L, "owner", 1,
                        Instant.parse("2026-12-02T00:00:30Z")), 1, 0, "key", "team-node"));

        assertEquals(StepResult.State.FAILED, result.state());
        assertTrue(result.errorMessage().contains("teamId=7"));
        verifyNoInteractions(payloads);
    }
}
```

- [x] **Step 2：运行确认失败**

Run: `JAVA_HOME="/d/Software Install Package/Java/jdk-21" mvn -pl aiworker-server -Dtest=TeamWorkflowAdapterTest test -B`

Expected: 编译失败 `TeamWorkflowAdapter(TeamWorkflowPort,PayloadStore)` 构造器不存在（功能缺失型 RED）。

- [x] **Step 3：最小实现**

`TeamWorkflowAdapter` 增加 `PayloadStore` 依赖并在成功分支落库：

```java
private final TeamWorkflowPort port;
private final PayloadStore payloads;
private final PebbleSubsetEvaluator pebble = new PebbleSubsetEvaluator();

@Autowired
public TeamWorkflowAdapter(TeamWorkflowPort port, PayloadStore payloads) {
    this.port = port;
    this.payloads = payloads;
}

// execute 成功分支：
String payloadUri = payloads.storeString(context.workspaceId(), result.content(), "text/plain");
return StepResult.succeeded(payloadUri, "text", result.content(), "team completed");
```

同步修正 `DagNodeAdapterRegistryTest` 中 `new TeamWorkflowAdapter(...)` 为 `new TeamWorkflowAdapter(port, mock(PayloadStore.class))`（或注入已 mock 的 store）。

- [x] **Step 4：验证**

Run: `JAVA_HOME="/d/Software Install Package/Java/jdk-21" mvn -pl aiworker-server -Dtest=TeamWorkflowAdapterTest,DagNodeAdapterRegistryTest,DefaultTeamWorkflowPortTest test -B`

Expected: 0 failures，0 errors，真实退出码 0。

**执行记录（Task 1）**
- RED：`TeamWorkflowAdapterTest` 因 `TeamWorkflowAdapter(TeamWorkflowPort,PayloadStore)` 构造器不存在而编译失败（功能缺失型 RED）。
- GREEN：成功分支写入 `PayloadStore` 并返回 `StepResult.succeeded(payloadUri, "text", content, "team completed")`；`DagNodeAdapterRegistryTest` 注入 mock `PayloadStore`。
- 验证：`-Dtest=TeamWorkflowAdapterTest,DagNodeAdapterRegistryTest,DefaultTeamWorkflowPortTest` → `Tests run: 9, Failures: 0, Errors: 0`，`MVN_EXIT=0`。

---

### Task 2：DAG 端到端 Team 节点验收（重试 / 取消 / 审计）

**Files:**
- Test: `aiworker-server/src/test/java/com/aiworker/workflow/runtime/DagWorkflowTeamNodeIntegrationTest.java`（新建）

**Interfaces:**
- Consumes: `WorkflowRunner.run(WorkflowGraph, WorkflowRunRequest)`、`WorkflowEventService.list(runId, workspaceId)`、`WorkflowRunMapper` / `WorkflowDagAttemptMapper`
- Produces: 无生产代码改动，除非测试暴露真实缺口。

- [x] **Step 1：写失败测试**

测试夹具：`@SpringBootTest` + H2（参照 `DagWorkflowPublishGateIntegrationTest`），`@TestConfiguration` 提供 `@Bean @Primary TeamWorkflowPort stubTeamPort()`，其中 `StubTeamPort` 记录每次调用（teamId、workspaceId、prompt、parentRunId、timeoutSecs、dispatchKey），支持按调用次序成功/抛错。

四个用例：

1. `teamNodeSucceedsAndPersistsAuditedOutput`
   - 图：`{"schemaVersion":"2.0","steps":[{"name":"team","mode":{"type":"team","teamId":7},"promptTemplate":"build"}],"edges":[]}`
   - `router.run(graph, new WorkflowRunRequest(2101L,1L,ws,"test",Map.of()))`
   - 断言：`state=succeeded`；`stubTeamPort.calls` 有 1 次且 `workspaceId=ws`；事件含 `node_started` 与 `node_completed`（`WorkflowEventService.list`）；`WorkflowRunStepEntity.outputRef` 非空（Task 1 落库后）。
2. `teamNodeRetryRunsOncePerAttemptWithoutDuplicateDispatch`
   - 同一图加 `"maxAttempts":2`；stub 第 1 次抛 `IllegalStateException("transient")`，第 2 次返回成功。
   - 断言：`state=succeeded`；`attemptMapper` 中该节点共 2 条 attempt，状态分别为 `failed`/`completed` 或均 completed（按 store 实际语义断言具体列）；两次 dispatchKey 互不相同（`runId:team:1:0` / `:2:0`）；每个 dispatchKey 仅出现一次（无重复副作用）。
3. `teamNodeTimeoutFailsRunWithActionableMessage`
   - stub 抛 `IllegalStateException("team node timed out: teamId=7, timeoutSecs=1, taskIds=[100]")`。
   - 断言：`state=failed`；`errorMessage` 含 `teamId=7` 与 `taskIds=[100]`；事件含 `node_failed`。
4. `teamNodeNodeKindIsTeamInStepRow`
   - 成功用例后断言 `WorkflowRunStepEntity.nodeKind == "TEAM"`。

- [x] **Step 2：运行确认失败**

Run: `JAVA_HOME="/d/Software Install Package/Java/jdk-21" mvn -pl aiworker-server -Dtest=DagWorkflowTeamNodeIntegrationTest test -B`

Expected: RED（测试类不存在或断言不满足）。若失败原因与预期不符（例如 team 图解析被拒），先修测试或定位真实缺口再实现。

- [x] **Step 3：最小实现（仅当测试暴露缺口）**

若 `outputRef` 为空说明 Task 1 未生效；若 `nodeKind` 缺失检查 `DagWorkflowStore.claim` 是否写入 `step.nodeKind().name()`（已存在，预期无需改）。除此之外不新增生产逻辑。

- [x] **Step 4：验证**

Run: `JAVA_HOME="/d/Software Install Package/Java/jdk-21" mvn -pl aiworker-server -Dtest=DagWorkflowTeamNodeIntegrationTest,DagNodeAdapterRegistryTest,DefaultTeamWorkflowPortTest test -B`

Expected: 0 failures，0 errors，真实退出码 0。

**执行记录（Task 2）**
- 夹具修正：显式 `classes=aiworkerApplication` 时嵌套 `@TestConfiguration` 不会被注册，改用 `@Import(StubTeamPortConfig.class)`。
- 测试暴露两处真实缺口并已修复：
  1. `DagWorkflowStore.complete` 将成功 attempt 落为 `succeeded`，但 `claim()` 仅把 `completed` 视为可重放（`DagWorkflowResumer` 同样写 `completed`），崩溃恢复无法复用已完成 attempt；改为 `succeeded/skipped → completed`。
  2. `DagWorkflowRunner` 终止分支丢弃节点错误明细，仅写 `node '<name>' failed`；改为拼接 `result.errorMessage()`，保留 `teamId`/`taskIds`/`workspaceId` 等可执行信息。
- 实际 4 用例：成功（outputRef 非空 + nodeKind=TEAM + node_started/node_succeeded）、重试（2 次 attempt、状态 `failed`/`completed`、dispatchKey 互异且唯一）、超时（错误含 `teamId=7`、`taskIds=[100]`、`node_failed`）、跨 workspace（错误含 `teamId=7`、`workspaceId=999`）。
- 验证：`-Dtest=DagWorkflowTeamNodeIntegrationTest,DagNodeAdapterRegistryTest,DefaultTeamWorkflowPortTest,TeamWorkflowAdapterTest` → `Tests run: 13, Failures: 0, Errors: 0`，`MVN_EXIT=0`。

---

### Task 3：路线图状态与验收记录

**Files:**
- Modify: `docs/superpowers/plans/2026-12-02-loopforge-full-alignment-plan.md`（Phase 4 状态）
- Modify: 本文件（勾选与执行记录）

- [x] **Step 1：更新勾选与执行记录**

记录真实测试数量、`MVN_EXIT`，以及 Phase 4 验收门禁逐条证据。

- [x] **Step 2：全量验收**

Run: `JAVA_HOME="/d/Software Install Package/Java/jdk-21" mvn -pl aiworker-server test -B`

Expected: 0 failures，0 errors，真实退出码 0。

**执行记录（Task 3）**
- 全量：`Tests run: 5050, Failures: 0, Errors: 0, Skipped: 69`，`MVN_EXIT=0`，`BUILD SUCCESS`（较 Phase 3 的 5044 增加 6 个 Team 用例）。
- 验收门禁逐条：
  1. 重试无重复副作用：`teamNodeRetryRunsOncePerAttemptWithoutDuplicateDispatch` 证明 2 次 attempt 的 dispatchKey 互异且唯一。
  2. 超时取消级联：`DefaultTeamWorkflowPortTest.timeoutCancelsOutstandingTasksAndInterruptsTheirRuns` 证明 `cancelTask + interruptRun`。
  3. 结果可审计：E2E 断言 step `outputRef` 非空、`node_started/node_succeeded/node_failed`；`DefaultTeamWorkflowPortTest` 断言 task metadata 含 `workflowRunId/nodeName/dispatchKey`（以及生产代码写入的 `parentRunId/attemptNo/reworkNo`）。
  4. 团队边界：`TeamTaskService.createTask` 既有校验未放宽；`DefaultTeamWorkflowPortTest` 证明 lead 不被派单、跨 workspace 拒绝。
  5. 全量退出码 0；未提交。

---

## Phase 4 验收门禁

- [x] Team 节点可重试且无重复副作用（attempt 级 dispatchKey 唯一，重试产生新 attempt）。
- [x] 超时/失败取消所有未终结任务并中断其运行（无孤儿）。
- [x] 结果可审计：step row `outputRef` 非空、事件含 node_started/completed/failed、team task metadata 携带 `parentRunId/workflowRunId/nodeName/attemptNo/reworkNo/dispatchKey`。
- [x] 保持团队关系边界：lead 不执行、非成员不可被指派、跨 workspace 拒绝。
- [x] 全量 `mvn -pl aiworker-server test` 真实退出码 0（5050 用例）；未提交。

## 自检清单

- 每个 Task 都有可失败测试、真实命令、预期失败原因与最小实现；无 TBD/TODO。
- 无新增迁移。
- 所有查询带 workspaceId；跨租户 not-found。
- 不改前端；team 节点仅在显式 `mode.type=team` 时生效。
