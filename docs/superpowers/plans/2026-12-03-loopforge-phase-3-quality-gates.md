# Phase 3：角色质量资产与验证门禁 实施计划

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 让每个数字员工拥有可配置的验证门禁（command / manual / mr），并在 DAG 执行的 after_execution 与 before_publish 两个阶段真实参与判定；门禁失败可驱动 loop / reject / fail / human，人工门禁可暂停并恢复。

**Architecture:** 门禁定义存于 `aiworker_agent_quality_gate`，按 workspace + agent 隔离。执行侧新增 `QualityGateEvaluator`，命令门禁通过沙箱执行器在 run workspace 内运行。运行时在节点成功后、批次落库前评估 after_execution 门禁，在 run 完成前评估 before_publish 门禁；人工门禁复用 `WorkflowRunPauseEntity` + `WorkflowResumeController`，以 `await_gate` / `await_gate_publish` 暂停类型接入 `DagWorkflowResumer.settle`。门禁结果写入 `aiworker_workflow_run_event`，并发布 `workflow:gate_*` hook 事件。

**Tech Stack:** Java 21、Spring Boot 3.5.16、MyBatis-Plus、Flyway（H2/MySQL/Kingbase）、JUnit 5、Mockito、`@SpringBootTest(webEnvironment=NONE)`、`@TempDir`。

**Spec:** `docs/superpowers/specs/2026-12-02-loopforge-full-alignment-design.md`（5.4 角色质量资产、6 Phase 3）

## Global Constraints

- JDK 21 显式：`JAVA_HOME="/d/Software Install Package/Java/jdk-21"`；Maven 串行；构建期间不改源码。
- 报告真实退出码：`mvn ... > log 2>&1; echo "MVN_EXIT=$?"`；禁止 `-q` 与隐藏失败的管道。
- 新迁移从 `V213` 起，`{h2,mysql,kingbase}` 三库同版本；不改已应用迁移。
- 所有查询带 `workspaceId`；跨租户返回 not-found 语义；门禁只作用于同 workspace 的 agent。
- 新能力默认关闭或保持旧行为：无门禁定义的 agent 行为完全不变。
- 不硬编码员工/角色清单；不新增 Redis/Kafka/MQ/ES/向量库。
- 不提交代码；`.qoder/` 不入库。
- 路径操作复用 `RunWorkspaceService` / `RunWorkspaceLayout`，不新增第二套目录拼装。

---

### Task 1：门禁定义存储与 REST API

**Files:**
- Create: `aiworker-server/src/main/resources/db/migration/{h2,mysql,kingbase}/V213__agent_quality_gate.sql`
- Create: `aiworker-server/src/main/java/com/aiworker/agent/quality/model/AgentQualityGateEntity.java`
- Create: `aiworker-server/src/main/java/com/aiworker/agent/quality/repository/AgentQualityGateMapper.java`
- Create: `aiworker-server/src/main/java/com/aiworker/agent/quality/AgentQualityGateService.java`
- Create: `aiworker-server/src/main/java/com/aiworker/agent/quality/controller/AgentQualityGateController.java`
- Test: `aiworker-server/src/test/java/com/aiworker/agent/quality/AgentQualityGateServiceTest.java`
- Test: `aiworker-server/src/test/java/com/aiworker/agent/quality/AgentQualityGateControllerTest.java`

**Interfaces:**
- Produces: `AgentQualityGateService.list(long agentId, long workspaceId): List<AgentQualityGateEntity>`。
- Produces: `AgentQualityGateService.create/update/delete(...)`；`activeFor(long agentId, long workspaceId, String stage)`；`activeForName(String agentName, long workspaceId, String stage)`。
- Produces: `record GateDefinition(String name, String mode, String stage, String onFailure, String executionScope, String command, Integer timeoutSecs, Boolean enabled, Integer sortOrder)`。
- Produces: `GET/POST /api/v1/agents/{agentId}/quality-gates`、`PUT/DELETE /api/v1/agents/{agentId}/quality-gates/{gateId}`。
- 表字段：`id, agent_id, workspace_id, name, mode, stage, on_failure, execution_scope, command_text, timeout_secs, enabled, sort_order, create_time, update_time`；唯一 `(agent_id, name)`。

- [x] **Step 1：失败测试**

`createRejectsInvalidModeAndMissingCommand`、`createDefaultsTimeoutAndEnabled`、`updateRejectsCrossWorkspaceGate`、`deleteRemovesOnlyOwnGate`、`activeForFiltersByStageAndEnabledAndSorts`、`activeForNameResolvesAgentInsideWorkspace`。控制器测试：own workspace CRUD；cross-workspace 403；unknown agent not found。

- [x] **Step 2：实现**

```java
// AgentQualityGateService 校验骨架
private static final Set<String> MODES = Set.of("command", "manual", "mr");
private static final Set<String> STAGES = Set.of("after_execution", "before_publish");
private static final Set<String> ON_FAILURE = Set.of("loop", "reject", "fail", "human");
private static final Set<String> SCOPES = Set.of("run", "repositories");

GateDefinition normalized(GateDefinition in) {
    if (in.name() == null || in.name().isBlank()) throw new IllegalArgumentException("quality gate name is required");
    if (!MODES.contains(in.mode())) throw new IllegalArgumentException("unknown quality gate mode: " + in.mode());
    if (!STAGES.contains(in.stage())) throw new IllegalArgumentException("unknown quality gate stage: " + in.stage());
    if (!ON_FAILURE.contains(in.onFailure())) throw new IllegalArgumentException("unknown onFailure: " + in.onFailure());
    if (!SCOPES.contains(in.executionScope())) throw new IllegalArgumentException("unknown executionScope: " + in.executionScope());
    if ("command".equals(in.mode()) && (in.command() == null || in.command().isBlank())) {
        throw new IllegalArgumentException("command gate requires a command: name=" + in.name());
    }
    ...
}
```

- 控制器沿用 `AgentBindingController` 的 `verifyAgentWorkspace` 语义：agent 不存在 → not found；`agent.workspaceId != X-Workspace-Id` → 403 `err.common.wrong_workspace`。读取 viewer，写入 member。
- 迁移同时 `ALTER TABLE aiworker_workflow_run_pause ADD COLUMN gate_id BIGINT` 与 `gate_name VARCHAR(128)`（供 Task 4 使用）。

- [x] **Step 3：验证通过**

Run: `JAVA_HOME="/d/Software Install Package/Java/jdk-21" mvn -pl aiworker-server -Dtest=AgentQualityGateServiceTest,AgentQualityGateControllerTest test -B`

Expected: 0 failures，0 errors，真实退出码 0。


**执行记录（2026-12-03）**
- 迁移 V213（h2/mysql/kingbase）：新建 `aiworker_agent_quality_gate`（唯一 `(agent_id, name)`，索引 `(workspace_id, agent_id, stage, enabled, sort_order)`）；同时为 `aiworker_workflow_run_pause` 增加 `gate_id` / `gate_name` 列供人工门禁使用。
- 实现 `AgentQualityGateEntity/Mapper/Service/Controller`；`GateDefinition` 9 字段；枚举校验 command/manual/mr、after_execution/before_publish、loop/reject/fail/human、run/repositories；command 模式强制命令；timeout 缺省 60（1..3600）、enabled 缺省 true、sortOrder 缺省 0；跨工作区 `quality gate not found: gateId=..., agentId=..., workspaceId=...`；重名 DuplicateKey → `quality gate name already exists`。
- 控制器路径 `/api/v1/agents/{agentId}/quality-gates`：读 viewer、写 member；agent 不存在 not found，工作区不符 403 `err.common.wrong_workspace`。
- 验证：`Tests run: 10, Failures: 0, Errors: 0, Skipped: 0`，`BUILD SUCCESS`，`MVN_EXIT=0`（先红后绿；红阶段为缺类编译失败 + R.code 约定 200 修正）。未提交。

---

### Task 2：命令门禁执行器与评估服务

**Files:**
- Create: `aiworker-server/src/main/java/com/aiworker/workflow/quality/GateCommandExecutor.java`
- Create: `aiworker-server/src/main/java/com/aiworker/workflow/quality/SandboxGateCommandExecutor.java`
- Create: `aiworker-server/src/main/java/com/aiworker/workflow/quality/QualityGateEvaluator.java`
- Create: `aiworker-server/src/main/java/com/aiworker/hook/event/WorkflowGateEvent.java`
- Modify: `aiworker-server/src/main/java/com/aiworker/hook/event/AiworkerHookEvent.java`（sealed permits 增加 `WorkflowGateEvent`）
- Test: `aiworker-server/src/test/java/com/aiworker/workflow/quality/QualityGateEvaluatorTest.java`

**Interfaces:**
- Produces: `interface GateCommandExecutor { GateCommandResult run(Path workspace, String command, int timeoutSecs); }`
- Produces: `record GateCommandResult(int exitCode, boolean timedOut, String stdout, String stderr)`。
- Produces: `QualityGateEvaluator.evaluate(WorkflowLease lease, WorkflowStep step, String stage): GateDecision`。
- Produces: `record GateDecision(boolean blocked, boolean requiresHuman, String onFailure, String message, Long gateId, String gateName)`。
- 配置复用沙箱：`aiworker.sandbox.enabled` 关闭时命令门禁 fail-closed（`sandbox disabled; cannot run command gate ...`）。

- [x] **Step 1：失败测试**

`passesWhenAgentHasNoGates`、`commandGateFailsOnNonZeroExit`、`commandGateFailsOnTimeout`、`manualGateRequiresHuman`、`commandGateFailsClosedWithoutSandbox`、`repositoriesScopeRunsInsideReposDir`、`emitsGateEventAndHook`。

- [x] **Step 2：实现**

```java
public GateDecision evaluate(WorkflowLease lease, WorkflowStep step, String stage) {
    List<AgentQualityGateEntity> gates = resolveGates(step, lease.workspaceId(), stage);
    Path runDir = runWorkspace.ensure(lease.workspaceId(), lease.runId());
    for (AgentQualityGateEntity gate : gates) {
        if ("manual".equals(gate.getMode())) {
            event(lease, step, gate, "gate_paused", null);
            return new GateDecision(true, true, gate.getOnFailure(), "manual gate awaiting approval: " + gate.getName(),
                    gate.getId(), gate.getName());
        }
        if ("mr".equals(gate.getMode())) {
            return blocked(lease, step, gate, "mr gate requires Phase 5 MR integration: " + gate.getName());
        }
        GateCommandExecutor executor = commandExecutor.getIfAvailable();
        if (executor == null) {
            return blocked(lease, step, gate, "sandbox disabled; cannot run command gate " + gate.getName());
        }
        Path cwd = "repositories".equals(gate.getExecutionScope()) ? reposDir(runDir, gate) : runDir;
        GateCommandResult result = executor.run(cwd, gate.getCommandText(), gate.getTimeoutSecs());
        if (result.timedOut() || result.exitCode() != 0) {
            return blocked(lease, step, gate, "gate failed: " + gate.getName() + ", exitCode=" + result.exitCode()
                    + ", timedOut=" + result.timedOut() + ", stderr=" + abbreviate(result.stderr()));
        }
        event(lease, step, gate, "gate_passed", result.exitCode());
    }
    return GateDecision.pass();
}
```

- 事件：`events.append(lease, "gate_passed"|"gate_failed"|"gate_paused", step.name(), payload)`。
- Hook：`publisher.publishEvent(WorkflowGateEvent.of(action, workspaceId, runId, agentId, gateId, payload))`。

- [x] **Step 3：验证通过**

Run: `JAVA_HOME="/d/Software Install Package/Java/jdk-21" mvn -pl aiworker-server -Dtest=QualityGateEvaluatorTest test -B`

Expected: 0 failures，0 errors，真实退出码 0。


**执行记录（2026-12-03）**
- 新增 `GateCommandExecutor`/`GateCommandResult`/`GateDecision`；`SandboxGateCommandExecutor` 复用 `SandboxService`（内存/CPU/PID 预算来自 `SandboxProperties`）；`QualityGateSandboxConfiguration` 仅在 `aiworker.sandbox.enabled=true` 注册执行器，缺失时评估器 fail-closed（`sandbox disabled; cannot run command gate <name>`）。
- `QualityGateEvaluator`：按阶段解析门禁（agentId 优先、否则 agentName），manual → `gate_paused` + requiresHuman，mr → 阻塞提示 Phase 5，command 非 0/超时 → `gate_failed`，全部通过 → `gate_passed`；`repositories` 作用域 cwd=`{runDir}/repos`；异常与非空结果均转阻塞；事件写入失败与 hook 发布失败仅告警。
- 新增 `WorkflowGateEvent`（`workflow:gate_*`）并加入 sealed permits；`WorkflowEventService` 载荷白名单补充 `gateId/gateName/gateStage/gateMode/onFailure/timedOut`。
- 验证：`Tests run: 7, Failures: 0, Errors: 0, Skipped: 0`，`BUILD SUCCESS`，`MVN_EXIT=0`（先红：缺类编译失败）。未提交。

---

### Task 3：after_execution 门禁接入 DAG（fail / loop / reject）

**Files:**
- Create: `aiworker-server/src/main/java/com/aiworker/workflow/runtime/GateReworkCoordinator.java`
- Modify: `aiworker-server/src/main/java/com/aiworker/workflow/runtime/DagWorkflowRunner.java`
- Modify: `aiworker-server/src/main/java/com/aiworker/workflow/repository/WorkflowRunMapper.java`（新增 fenced `advanceRework`）
- Test: `aiworker-server/src/test/java/com/aiworker/workflow/runtime/DagWorkflowGateIntegrationTest.java`

**Interfaces:**
- Consumes: Task 2 `QualityGateEvaluator`。
- Produces: `GateReworkCoordinator.begin(WorkflowLease, WorkflowGraph, WorkflowStep failed, String rejectTo, List<WorkflowRunStepEntity> rows, WorkflowRunContext context, Map<String, DagNodeStatus> statuses): int`，返回新 reworkNo 或 `-1`（耗尽）。
- 语义：`loop` = 回退同一节点；`reject` = 回退 `step.rejectTo()`；两者都复用 `ReworkPolicyEngine` 的 `maxReworks / retryStrategy` 与 `affectedNodes`。

- [x] **Step 1：失败测试**

`commandGateFailureFailsRun`、`loopGateRerunsSameNodeUpToMaxReworks`、`rejectGateRerunsFromRejectToAndSkipsUnaffected`、`noGateDefinitionKeepsExistingBehavior`、`gateEventsAreAppendedInOrder`。

- [x] **Step 2：实现**

- `prepareNode` 在 artifact contract 校验通过后调用 `evaluator.evaluate(lease, step, "after_execution")`。
- 非人工失败：
  - `fail` → `StepResult.failed(gate.message())`；
  - `loop` → 记录失败 attempt 后 `attemptNo++` 重跑本节点，预算取 `step.maxReworks()`（null → 1）；
  - `reject` → 返回带 `gate` 的 `NodeOutcome`，由 `completeBatch` 落库后调用 `GateReworkCoordinator.begin(...)`，从 `rejectTo` 重跑并 carry-forward 未受影响行；预算耗尽或 `rejectTo` 缺失 → run failed。
- `completeBatch` 中每次 rework 后 `continue` 主循环；同批多门禁按 stepIndex 顺序处理，已重新纳入的节点在下一批执行。
- 事件：`gate_failed`、`gate_loop`、`gate_reject`（含 `gateId/gateName/reworkNo/affected`）。

- [x] **Step 3：验证通过**

Run: `JAVA_HOME="/d/Software Install Package/Java/jdk-21" mvn -pl aiworker-server -Dtest=DagWorkflowGateIntegrationTest,DagWorkflowResumeIntegrationTest test -B`

Expected: 0 failures，0 errors，真实退出码 0。

执行记录（2026-12-03）：
- `DagWorkflowGateIntegrationTest`：5 tests，0 failures，0 errors。
- 联合验证：19 tests（Gate 5 + Resume 14），0 failures，0 errors，`MVN_EXIT=0`，`BUILD SUCCESS`。
- 实现要点：`prepareNode` 成功节点后评估 `after_execution` 门禁，门禁失败不进入 attempt 重试；`completeBatch` 按 stepIndex 取首个 gate-blocked outcome，`fail/unknown/human(占位)` 直接失败，`loop` 回退本节点，`reject` 回退 `rejectTo`；`GateReworkCoordinator` 通过 fenced `advanceRework` 递增 `current_rework_no`、carry-forward 未受影响行并清理 status/routes/output，预算耗尽或 `rejectTo` 缺失时返回可诊断失败消息。

---

### Task 4：人工门禁暂停与恢复

**Files:**
- Modify: `aiworker-server/src/main/java/com/aiworker/workflow/model/WorkflowRunPauseEntity.java`（`gateId`, `gateName`）
- Modify: `aiworker-server/src/main/java/com/aiworker/workflow/runtime/DagWorkflowRunner.java`（batch 内创建 `await_gate` 暂停）
- Modify: `aiworker-server/src/main/java/com/aiworker/workflow/runtime/DagWorkflowResumer.java`（`settleGate` 分支）
- Test: `aiworker-server/src/test/java/com/aiworker/workflow/runtime/DagWorkflowGateResumeIntegrationTest.java`

**Interfaces:**
- Produces: 暂停类型 `await_gate`（锚定已成功的节点行）与 `await_gate_publish`（锚定最后成功节点行）。
- `DagWorkflowResumer.settle` 在既有 approval 校验之前分派：`if ("await_gate".equals(pause.getPauseKind()) || "await_gate_publish".equals(...)) return settleGate(...)`。

- [x] **Step 1：失败测试**

`manualGatePausesAfterNodeSuccess`、`approvedGateResumesAndCompletes`、`rejectedGateWithFailPolicyFailsRun`、`rejectedGateWithRejectPolicyRerunsFromRejectTo`、`crossWorkspaceCannotResumeGate`。

- [x] **Step 2：实现**

- batch 落库成功后，若 `GateDecision.requiresHuman`：插入 pause 行（`pauseKind=await_gate`, `gateId`, `gateName`, `pauseToken`, `stepId`, `attemptNo`, `reworkNo`），`store.pauseRun`，checkpoint 后返回 paused。
- `settleGate`：
  - APPROVED → `resumePaused`（reworkNo 不变），返回 running，由 `runner.resume` 继续；锚定节点保持 succeeded。
  - REJECTED → 读取门禁 `onFailure`：`fail`/`human` → `finishPaused("failed", ...)`；`loop` → 从锚定节点重跑；`reject` → 从锚定节点 `rejectTo` 重跑；预算耗尽 → failed。
  - TIMEOUT/CANCELLED → failed，消息含 runId、gateId、stepName。
- 恢复事件：`gate_approved` / `gate_rejected`，并发布 `workflow:gate_resolved` hook。

- [x] **Step 3：验证通过**

Run: `JAVA_HOME="/d/Software Install Package/Java/jdk-21" mvn -pl aiworker-server -Dtest=DagWorkflowGateResumeIntegrationTest,WorkflowResumeControllerTest test -B`

Expected: 0 failures，0 errors，真实退出码 0。

执行记录（2026-12-03）：
- `DagWorkflowGateResumeIntegrationTest`：5 tests；`WorkflowResumeControllerTest`：5 tests；合计 10 tests，0 failures，0 errors，`MVN_EXIT=0`，`BUILD SUCCESS`。
- `AgentQualityGateServiceTest` 新增 `findReturnsGateScopedToCallerWorkspace` / `findCrossWorkspaceReturnsNull`，9 tests 全绿。
- 实现要点：manual 门禁在节点成果落库后插入 `await_gate` 暂停（锚定 succeeded 行，记录 gateId/gateName/attempt/rework），`DagWorkflowResumer.settleGate` 在 approval 校验前分派；批准仅重开租约并续跑，拒绝按门禁 `onFailure` 处理：`fail/human` 失败、`loop` 重跑锚定节点、`reject` 回到 `rejectTo`，预算受 `maxReworks` 约束；恢复写 `gate_approved`/`gate_rejected` 事件并发布 `workflow:gate_*` hook。

---

### Task 5：before_publish 门禁阻塞发布

**Files:**
- Modify: `aiworker-server/src/main/java/com/aiworker/workflow/runtime/DagWorkflowRunner.java`（`decision.runSucceeded()` 分支）
- Test: `aiworker-server/src/test/java/com/aiworker/workflow/runtime/DagWorkflowPublishGateIntegrationTest.java`

**Interfaces:**
- 复用 Task 2/3/4 的评估、rework 与暂停能力；before_publish 门禁按 run 内执行过的 agent 去重后评估。
- manual 门禁锚定当前 reworkNo 下最后一个 succeeded 节点行，暂停类型 `await_gate_publish`。

- [x] **Step 1：失败测试**

`publishGateFailureBlocksRunCompletion`、`publishGateRunsOnlyForExecutedAgents`、`manualPublishGatePausesBeforeCompletion`、`approvedPublishGateFinishesRun`、`gateFailureEmitsAuditAndHookEvent`、`rejectedLoopPublishGateRerunsAnchoredNode`。

- [x] **Step 2：实现**

- 在 `decision.runSucceeded()` 时先评估 before_publish：`loop/reject` 走 `GateReworkCoordinator`，`fail` 直接 `finish(false)`，`human` 创建 `await_gate_publish` 暂停并返回 paused。
- 只有成功执行过节点的 agent 参与评估（同 workspace 去重），避免未使用 agent 的门禁误伤。
- 审计载荷含 `stage=before_publish`, `gateId`, `gateName`, `mode`, `agentId`。
- 已批准的 manual 发布门禁按 `(runId, gateId, reworkNo)` 识别并跳过，避免恢复后再次评估重复插入同一 `uk_wf_pause_attempt` 暂停行（后续 reworkNo 递增会让门禁重新生效）。

- [x] **Step 3：验证通过**

Run: `JAVA_HOME="/d/Software Install Package/Java/jdk-21" mvn -pl aiworker-server -Dtest=DagWorkflowPublishGateIntegrationTest,DagWorkflowGateResumeIntegrationTest test -B`

Expected: 0 failures，0 errors，真实退出码 0。

执行记录（2026-12-03）：
- `DagWorkflowPublishGateIntegrationTest`：6 tests；`DagWorkflowGateResumeIntegrationTest`：5 tests；合计 11 tests，0 failures，0 errors，`MVN_EXIT=0`，`BUILD SUCCESS`。
- 实现要点：发布门禁复用 `applyPublishGates`，按当前 reworkNo 的 succeeded 节点行以 `agentId` 去重锚定；`fail` → 运行失败，`loop/reject` → `GateReworkCoordinator` 重跑，`human` → `await_gate_publish` 暂停（可被 `settleGate` 恢复）；`agentId` 加入事件载荷白名单。
- 排查记录：测试图带显式 `agentId` 时 `StubAgentInvoker` 不认识该 id 导致节点调用失败（`unknown agentId`），补充 `StubAgentInvoker.register(name, id)` 绑定真实 DB id；审计载荷经全局 Long→String 序列化，断言按字符串比较。

---

### Task 6：executor / model / effort 能力目录

**Files:**
- Create: `aiworker-server/src/main/java/com/aiworker/agent/quality/AgentCapabilityCatalogService.java`
- Create: `aiworker-server/src/main/java/com/aiworker/agent/quality/controller/AgentCapabilityCatalogController.java`
- Test: `aiworker-server/src/test/java/com/aiworker/agent/quality/AgentCapabilityCatalogServiceTest.java`

**Interfaces:**
- Produces: `GET /api/v1/agents/{agentId}/quality-capabilities` → `{agentType, modelName, effectiveModel, defaultThinkingLevel, thinkingLevels, enabledGateCount, stages}`。
- 只读聚合，不新增表；模型目录复用 `ModelConfigService` / `ModelProviderService`，thinking levels 固定 `off/low/medium/high/max` 与 `AgentEntity.defaultThinkingLevel` 一致。

- [x] **Step 1：失败测试**

`catalogListsThinkingLevelsAndEffectiveModel`、`catalogCountsOnlyEnabledGates`、`crossWorkspaceAgentIsNotFound`。

- [x] **Step 2：实现与验证**

Run: `JAVA_HOME="/d/Software Install Package/Java/jdk-21" mvn -pl aiworker-server -Dtest=AgentCapabilityCatalogServiceTest test -B`

Expected: 0 failures，0 errors，真实退出码 0。

执行记录（2026-12-03）：
- `AgentCapabilityCatalogServiceTest`：3 tests，0 failures，0 errors，`MVN_EXIT=0`，`BUILD SUCCESS`。
- 实现要点：`AgentCapabilityCatalogService.catalog(agentId, workspaceId)` 只读聚合 `agentType`、`modelName`、`effectiveModel`（未显式配置时回退 `ModelConfigService.getDefaultModel()`）、`defaultThinkingLevel`、固定 `thinkingLevels`（off/low/medium/high/max）、`enabledGateCount`（仅统计启用门禁）、`stages`（after_execution/before_publish）；agent 查询带 workspaceId，跨租户按 not-found 处理。
- 控制器 `AgentCapabilityCatalogController` 暴露 `GET /api/v1/agents/{agentId}/quality-capabilities`，复用门禁控制器的 workspace 校验（跨租户 403、未知 agent 404），跨租户 id 不可探测。

---

## Phase 3 验收门禁

- [x] 命令门禁非零退出/超时阻止节点成功；无门禁定义时行为不变。
- [x] 门禁失败可驱动 loop / reject / fail / human，rework 受 `maxReworks` 约束。
- [x] manual 门禁暂停后可由 `POST /api/v1/workflows/runs/{runId}/resume` 批准或拒绝；跨租户不能恢复。
- [x] before_publish 门禁在 run 完成前拦截；批准后正常完成。
- [x] 每个门禁结果写入 `aiworker_workflow_run_event`，并发布 `workflow:gate_*` hook 事件。
- [x] 跨租户门禁定义/执行返回 not-found；门禁只作用于同 workspace agent。
- [x] 全量 `mvn -pl aiworker-server test` 真实退出码 0；未提交。

验收记录（2026-12-03）：
- 全量 `JAVA_HOME="/d/Software Install Package/Java/jdk-21" mvn -pl aiworker-server test -B`：`Tests run: 5044, Failures: 0, Errors: 0, Skipped: 69`，`MVN_EXIT=0`，`BUILD SUCCESS`。
- 本阶段无新增迁移（沿用 V213 的门禁列），三库版本一致；未提交任何代码。

## 自检清单

- 每个 Task 都有可失败测试、真实命令、预期失败原因与最小实现；无 TBD/TODO。
- 迁移仅新增 V213，三库同版本；不改 V212 及更早。
- 所有新增查询带 workspaceId；路径经 `RunWorkspaceService` containment。
- 命令门禁沙箱关闭时 fail-closed；manual/mr 无副作用。
- 不改前端；新能力仅对显式配置门禁的 agent 生效。
