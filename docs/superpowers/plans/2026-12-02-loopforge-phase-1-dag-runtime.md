# LoopForge Phase 1：Workflow DAG 执行内核实施计划

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 在完全保留 v1 线性工作流语义的前提下，交付默认关闭、显式启用的 v2 DAG 执行内核，覆盖依赖调度、并行汇合、条件/失败路径、五类节点、有界重试返工、不可变快照、权威事件、租约 fencing、崩溃恢复、暂停恢复与 trigger 去重。

**Architecture:** v1 继续由现有 `WorkflowRunner` 执行；`schemaVersion = "2.0"` 且 `aiworker.workflow.dag-runtime.enabled=true` 时路由到独立 `DagWorkflowRunner`。编译器把显式 edges 编译为不可变 IR，纯调度器只依赖状态集合，持久化执行器通过数据库租约和稳定 attempt dispatch key 接管崩溃运行。暂停恢复复用现有 token/审批入口，但 v2 从运行快照恢复控制流。

**Tech Stack:** Java 21、Spring Boot 3.5.16、Spring AI 1.1.8、MyBatis-Plus、Flyway（H2/MySQL/Kingbase）、Pebble 子集、JUnit 5、Mockito、H2、docker-java 3.4.2、JDK 21 虚拟线程。

**Spec:** `docs/superpowers/specs/2026-12-02-loopforge-full-alignment-design.md` Phase 1（202–213 行）；总计划 `docs/superpowers/plans/2026-12-02-loopforge-full-alignment-plan.md`。

## Global Constraints

- 使用 JDK 21：`D:\Software Install Package\Java\jdk-21`。
- Maven 必须串行执行，构建期间不修改源码；不得并行启动多个 Maven 进程。
- 报告真实 Maven 退出码，不使用 `mvn -q` 或管道掩盖失败；每个命令原样回显退出码。
- 不提交代码，不执行 `git add`、`git commit`、`git push`，除非用户在执行阶段另行明确要求。
- 不引入 Redis、Kafka、RabbitMQ、Elasticsearch 或向量数据库。
- 新能力默认关闭：`aiworker.workflow.dag-runtime.enabled` 默认 `false`；旧 JSON、旧 run 和旧 API 保持原行为。
- v2 必须 fail-closed：版本、边引用、表达式、节点配置、租户或恢复状态不合法时拒绝运行，不得退化为线性执行。
- 新迁移从 V203 开始，H2、MySQL、Kingbase 各一份；不修改 V96 或任何已应用迁移。
- 保留现有 API、SSE 事件名、审批 token、`fan_out` 分支快照隔离、按 stepIndex 升序的 later-index-wins 合并及租户隔离。
- 新代码使用项目现有包结构、Lombok/日志/SLF4J 与 MyBatis-Plus 约定；不得把外部服务调用放在数据库事务或行锁内。
- 数据库排查只读；本计划中的迁移只通过正常 Flyway 启动验证，不手工执行生产数据库写操作。
- 所有时间比较使用 UTC 实例 `Instant` 或项目现有 `LocalDateTime` 的数据库时钟；测试通过注入 `Clock` 固定时间，不使用无界等待。
- 每个任务完成后运行该任务测试，再运行列出的回归测试；只有真实退出码为 0 才进入下一任务。

## 执行前检查与共用命令

- 确认 Phase 0 最终回归已由用户确认；本计划不代替 Phase 0。
- 确认工作树只包含执行任务所需改动；执行者不得提交。
- 每个任务的 Maven 命令都在仓库根 `D:\projectFile\myProject\AIWorker` 运行。Git Bash 形式如下；`<Test>` 必须替换成该任务列出的真实类名：

```bash
cd "D:/projectFile/myProject/AIWorker"
export JAVA_HOME="/d/Software Install Package/Java/jdk-21"
export PATH="$JAVA_HOME/bin:$PATH"
mvn -pl aiworker-server -Dtest=<Test> test
rc=$?
printf 'MAVEN_EXIT_CODE=%s\n' "$rc"
exit "$rc"
```

- 测试类不存在、测试数为 0 或编译失败都不是预期失败；只有列出的断言/异常才是红灯证据。
- 下文“精确改动”中的代码是最小可运行主体；异常消息必须保持测试断言的原文，其他日志可沿用项目风格。
- 除 Task 3 的迁移外，不得更改数据库已有列的类型或删除数据；新增列必须允许 NULL 或有兼容默认值。

## 文件结构与职责

| 文件 | 职责 |
|---|---|
| `workflow/compiler/ir/WorkflowEdge.java`、`WorkflowGraph.java`、`WorkflowStep.java`、`NodeKind.java`、`ReworkPolicy.java`、`EdgeKind.java` | v2 不可变 IR；保留所有旧构造器 |
| `workflow/compiler/WorkflowParser.java`、`WorkflowSchemaValidator.java`、`WorkflowDagValidator.java`、`OutputContentTypeChecker.java` | v2 解析、fail-closed 结构/引用/环/表达式校验 |
| `db/migration/{h2,mysql,kingbase}/V203__workflow_dag_runtime.sql`、`V204__workflow_event_append_only.sql`、`V209__trigger_dispatch_dedup.sql` | 运行元数据、快照引用、事件、attempt、租约、事件只读保护、trigger 去重 |
| `workflow/model/WorkflowRunEventEntity.java`、`WorkflowDagAttemptEntity.java`、`WorkflowTriggerDispatchEntity.java` 及 mapper | 新持久化契约 |
| `workflow/runtime/DagRunSnapshotService.java`、`WorkflowEventService.java`、`WorkflowLeaseService.java` | 快照、权威事件、租约三个独立服务 |
| `workflow/runtime/DagScheduler.java`、`DagNodeStatus.java`、`DagDecision.java` | 无副作用确定性调度 |
| `workflow/runtime/DagNodeAdapter.java`、`DagNodeAdapterRegistry.java`、`TeamWorkflowPort.java`、`SopWorkflowPort.java`、五个适配器 | 节点执行边界；适配器不直接改 context |
| `workflow/runtime/ReworkPolicyEngine.java`、`ReworkDecision.java` | 有界 retry/rework 决策 |
| `workflow/runtime/DagWorkflowRunner.java`、`DagWorkflowResumer.java` | 持久化 DAG 调度、attempt 接管、暂停恢复 |
| `WorkflowRunner.java`、`WorkflowResumer.java`、`ApprovalResumeBridge.java`、`TriggerDispatcher.java`、`TriggerEventIngestService.java` | 兼容路由；旧路径不改变 |
| `application.yml` | 默认关闭的 DAG 开关 |

## 执行记录（2026-12-02）

- Task 1–2 已完成：21 + 45 个聚焦测试通过，Maven 退出码均为 0。
- Task 3 已完成：V203 与 schema 回归 6 个测试通过，Maven 退出码 0；V96 的暂停唯一索引在 V203 中替换为包含 attempt/rework 的四列索引。
- Task 4 已完成：快照、路由及 v1 回归 11 个测试通过，Maven 退出码 0；关闭 DAG 开关时 v2 在建运行行前失败。
- Task 5 已完成：事件与 schema 回归 6 个测试通过，Maven 退出码 0；后续补齐 payload 白名单后，事件/租约/schema 联合回归 13 个测试通过，退出码 0。事件仅允许 `runtimeVersion/schemaVersion/snapshotRef/nodeKind/state/reason/attempt/rework/generation/dispatchKey/durationMs/exitCode/outputRef/errorType/errorMessage/retryAfterMs/triggerEventId/triggerType`，并递归拒绝 prompt、凭证、token 等敏感字段。
- Task 6 已完成：8 个租约/schema 测试通过，Maven 退出码 0。acquire 使用运行行锁；续租额外要求 `lease_expires_at > now`，过期租约必须先被新代接管；release 带 owner/generation/state 条件。Task 12 的 step/event/attempt/pause/completion 写路径仍必须统一带 generation 条件。
- Task 7 已完成：调度器与 v2 图回归 7 个测试通过，Maven 退出码 0。
- Task 8 已完成：路由、调度器、编译器回归 15 个测试通过，Maven 退出码 0。实现修正：join 等待所有普通前驱终态；任一前驱未恢复失败时，即使另一分支成功也跳过 join；false conditional 的后代在固定点迭代中一并 skipped。
- Task 9 已完成：适配器、team 端口、v1 runner 与 ACL 回归 20 个测试通过，Maven 退出码 0。实际 API 核对后修正端口签名为 `run(teamId, workspaceId, prompt, parentRunId, timeoutSecs, DagExecution)`；现有 task board 要求单任务指定成员，因此 team 节点为每名非 lead 成员创建受控任务并汇合，不任意挑选一名成员。`DagExecution` 增加 `nodeName` 并保留原四参数构造器；新增 `DefaultTeamWorkflowPort` 与 `AgentNodeInvoker`。
- Task 11 已完成：`ReworkDecision` 与 `ReworkPolicyEngine` 实现有界 retry/rework、targeted/full 影响集合及非法 rejectTo 拒绝；策略、DAG 编译器与 schema 回归 21 个测试通过，退出码 0。
- Task 10 已完成：script 仅走 sandbox，approval 复用旧 pause/token，SOP 通过 workspace-scoped port 调用；`NodeOutputCodec` 仅允许 text/json。独立复核发现并已用真实 Spring 回归复现默认 sandbox 关闭时的适配器强制实例化问题；修复为条件注册，并补工作目录创建、真实路径 containment、超时上限、JSON 声明校验。旧审批/registry/sandbox 回归 24 个测试通过，退出码 0。补充缺陷均先复现再修复：快照原序列化缺少 `mode.type` 导致无法重解析；Windows directory junction 可在 workspace 级逃逸并提前创建 run 目录。最终 snapshot/adapter 回归 13 个测试通过、0 跳过，退出码 0。生产 SOP 子流程端口当前显式失败，需在 Task 12–13 接入快照/子运行后补齐，不能宣称端到端可用。
- Task 12 独立复核补充门禁：`claimExpiredLease` 必须限定 `state='running'`；step 需要包含 attempt/rework 的逻辑唯一键；event/step/attempt 写入全部使用 SQL generation fencing；`run_started` 必须在 acquire 后写；随机 payload URI 的崩溃幂等与完成事件 after-commit/outbox 窗口必须在实现中明确处理。
- Task 11–12 计划校正：targeted_fix 虽只返回 rejectTo，持久化恢复仍须重置其全部后代，否则旧成功状态会跳过返工。crashed dispatched attempt 在缺少可验证幂等契约时统一转 `needs_manual_review`，不自动重放；原验收示例因此改为断言成功节点不重放、未确认节点不重跑。完成事件在没有 outbox 前只能承诺 at-least-once + 下游 dedup，不能宣称恰好一次。
- Task 12 已完成：持久化启动/lease fencing、并行 join、有界重试、保守恢复、自动恢复调度与 `run_started` 幂等已落地。V206 增加步骤逻辑 attempt 唯一键并放宽节点名/dispatch key；V207 在 H2/MySQL/Kingbase 三库增加 `routes_json`，路由与步骤完成同事务持久化。恢复按 ready 批次的最终合并输出求值条件路由，并持久化每个目标的 true/false 决策，避免恢复时错误重算；损坏、缺失、不完整或状态/边类型不一致的路由均 fail-closed。恢复前强制校验步骤索引/名称身份、终态状态与 succeeded 输出引用，产物不可读同样终态失败；损坏 run 按条隔离，不阻塞恢复批次。最终验证：增量聚焦 2/2、完整 `Dag*Test` 59/59、Task 12 联合回归 57/57、schema 冒烟 6/6，Maven 退出码均为 0；最终独立复核无遗留 P0/P1，未提交。
- Task 13 已完成：v2 resume 委托 `DagWorkflowResumer`，v1 线性路径保持不变；V208 三库增加 run 级 `current_rework_no`，审批结算、代际 fencing、暂停/失败原子转换、条件路由输出合并、并行审批独立恢复、崩溃后继续已提交 resume 均已落地。返工范围限制为返工点到被拒审批的潜在路径及被拒审批下游，既清除了可能被新路由激活的旧 `SKIPPED` 行，又保留无关活跃旁支；携带 paused 行使用专用 SQL 仅重绑 `step_id`，避免 MyBatis-Plus `ALWAYS` 字段清空历史 `attempt_no/rework_no`。独立复核的“新激活条件旁支保持 SKIPPED”已用失败回归复现并修复；“并行条件审批 paused 行立即恢复失败”未复现，已补真实集成回归覆盖。最终验证：Phase 1.6 联合回归 33/33、扩展 DAG/恢复/schema/v1 回归 93/93，Maven 退出码均为 0；未提交。
- Task 14 已完成：V209 在 H2/MySQL/Kingbase 三库新增 `aiworker_workflow_trigger_dispatch`，`event_id` 全局唯一，MySQL 使用 `utf8mb4_0900_bin`（NO PAD、大小写敏感）。全局 eventId 走 reserved→succeeded / reserved→released 三态 claim：同 owner 返回 DUPLICATE，跨 workspace/trigger 复用直接抛错；complete/release 均要求同 workspace 且以 `reserved` 为前置，released 保留原 owner 的 tombstone 并仅允许原 owner 原子重占，succeeded 永久不可回退。无 eventId 的 fallback 键带 workspaceId+triggerId，并用 `ORDER_MAP_ENTRIES_BY_KEYS` 规范化 JSON——`TriggerEventEnvelope` 的 `Map.copyOf` 迭代顺序受 JVM 级 SALT 影响，不规范化会在跨实例/重启后算出不同 hash 而失效。异步池队列满时 CallerRuns 背压，executor 关闭后拒绝提交并 release；skipped/failed 均释放 claim 以便同一 eventId 重试。首轮四项复核问题（fallback 跨租户误拦、release 删行可被抢、shutdown 静默丢任务、MySQL PAD SPACE）均先失败回归再修复；第二轮复核的两项 P2 同样先红后绿：审计写入/异步提交失败路径的 release 异常不再逃出 `ingest()`（`TriggerEventIngestReleaseFailureTest` 2/2），fallback 序列化与 Map 插入顺序无关（`TriggerPayloadDedupKeyTest` 2/2），并把 fallback 覆盖扩展到同 workspace 双 trigger。验证：聚焦触发回归 28/28；全量 4956 个用例、0 失败、0 错误、69 跳过，Maven 退出码 0；未提交。已知边界保留：claim 后进程崩溃或 FIRED 后 complete 失败会留下永久 reserved，`shutdownNow` 队列任务与 released 行清理依赖后续 outbox/claim lease，不以放宽唯一键或删除 succeeded 行规避。

---

### Task 1：扩展不可变 IR，保持 v1 构造兼容

**Files:**
- Create: `aiworker-server/src/main/java/com/aiworker/workflow/compiler/ir/WorkflowEdge.java`
- Create: `aiworker-server/src/main/java/com/aiworker/workflow/compiler/ir/EdgeKind.java`
- Create: `aiworker-server/src/main/java/com/aiworker/workflow/compiler/ir/NodeKind.java`
- Create: `aiworker-server/src/main/java/com/aiworker/workflow/compiler/ir/ReworkPolicy.java`
- Create: `aiworker-server/src/main/java/com/aiworker/workflow/compiler/ir/StepMode.java` 的新增 sealed 分支（修改现有文件）
- Modify: `aiworker-server/src/main/java/com/aiworker/workflow/compiler/ir/WorkflowGraph.java`
- Modify: `aiworker-server/src/main/java/com/aiworker/workflow/compiler/ir/WorkflowStep.java`
- Test: `aiworker-server/src/test/java/com/aiworker/workflow/compiler/ir/WorkflowGraphV2Test.java`

**Interfaces:**
- Produces: `record WorkflowEdge(String from, String to, EdgeKind kind, String expression)`。
- Produces: `enum EdgeKind { SUCCESS, FAILURE, CONDITIONAL }`；`enum NodeKind { AGENT, TEAM, SCRIPT, APPROVAL, SOP }`；`enum ReworkPolicy { TARGETED_FIX, FULL_REDO }`。
- Produces: `WorkflowGraph(String schemaVersion, List<WorkflowInput> inputs, List<WorkflowStep> steps, List<WorkflowEdge> edges)`，并保留旧三参数构造器。
- Produces: `WorkflowStep` 新增末尾字段 `NodeKind nodeKind, ReworkPolicy reworkPolicy`；保留现有 9 参数和 13 参数构造器。
- Produces: `StepMode.Agent()`、`StepMode.Team(Long teamId)`、`StepMode.Script(String command)`、`StepMode.Approval(String approvalKind, List<String> approverChannels, String approvalMessage, Integer timeoutSecs)`、`StepMode.Sop(String sopCode)`；各分支 `typeName()` 分别为 `agent/team/script/approval/sop`。

- [ ] **Step 1：编写失败测试**

```java
package com.aiworker.workflow.compiler.ir;

import org.junit.jupiter.api.Test;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class WorkflowGraphV2Test {
    @Test
    void v2EdgesAreImmutableAndLegacyConstructorsStillWork() {
        var edge = new WorkflowEdge("a", "b", EdgeKind.SUCCESS, null);
        var graph = new WorkflowGraph("2.0", List.of(), List.of(), List.of(edge));
        assertEquals("a", graph.edges().get(0).from());
        assertThrows(UnsupportedOperationException.class, () -> graph.edges().clear());

        var legacyGraph = new WorkflowGraph("1.0", List.of(), List.of());
        assertTrue(legacyGraph.edges().isEmpty());

        var sequential = new WorkflowStep("a", "agent-a", null, "p",
                new StepMode.Sequential(), 30, new ErrorMode.Fail(), "out", "text");
        assertNull(sequential.nodeKind());
        assertNull(sequential.reworkPolicy());

        var agent = new WorkflowStep("a", null, null, null, new StepMode.Agent(),
                30, new ErrorMode.Fail(), "out", "text", null, 1, 1, null,
                NodeKind.AGENT, ReworkPolicy.TARGETED_FIX);
        assertEquals(NodeKind.AGENT, agent.nodeKind());
    }
}
```

- [ ] **Step 2：运行并确认失败**

Run: `mvn -pl aiworker-server -Dtest=WorkflowGraphV2Test test`

Expected: 编译失败，`cannot find symbol: WorkflowEdge/EdgeKind/NodeKind/ReworkPolicy`；这是新增类型的预期红灯。

- [ ] **Step 3：最小实现**

创建四个新类型；`WorkflowGraph` 使用以下完整主体：

```java
public record WorkflowGraph(String schemaVersion, List<WorkflowInput> inputs,
                            List<WorkflowStep> steps, List<WorkflowEdge> edges) {
    public WorkflowGraph(String schemaVersion, List<WorkflowInput> inputs, List<WorkflowStep> steps) {
        this(schemaVersion, inputs, steps, List.of());
    }
    public WorkflowGraph {
        inputs = inputs == null ? List.of() : List.copyOf(inputs);
        steps = steps == null ? List.of() : List.copyOf(steps);
        edges = edges == null ? List.of() : List.copyOf(edges);
    }
}
```

`WorkflowStep` 保留两个旧构造器，并增加：

```java
public WorkflowStep(String name, String agentName, Long agentId, String promptTemplate,
                    StepMode mode, Integer timeoutSecs, ErrorMode errorMode,
                    String outputVar, String outputContentType, String rejectTo,
                    Integer maxAttempts, Integer maxReworks,
                    com.aiworker.workflow.artifact.ArtifactContract artifactContract) {
    this(name, agentName, agentId, promptTemplate, mode, timeoutSecs, errorMode,
            outputVar, outputContentType, rejectTo, maxAttempts, maxReworks,
            artifactContract, null, null);
}
```

在 `StepMode` sealed 接口中新增五个 record，并为每个 `typeName()` 返回对应字符串。全仓库对 `StepMode` 的 exhaustive switch 增加这五个分支；对 `NodeKind` 未知值使用 `default -> throw new IllegalArgumentException("unsupported node kind: " + nodeKind)`，不得静默跳过。

- [ ] **Step 4：验证通过**

Run: `mvn -pl aiworker-server -Dtest=WorkflowGraphV2Test,WorkflowParserTest,WorkflowSchemaValidatorTest test`

Expected: PASS，真实退出码 0；旧测试无需修改。

- [ ] **Step 5：兼容性门禁**

通过标准：旧构造器全部保留；`edges` 不可变；旧三参数 graph 的 `edges()` 为空；五个新 mode 的类型名稳定；所有 exhaustive switch 编译通过。

---

### Task 2：v2 解析、节点策略校验与 DAG fail-closed 编译

**Files:**
- Modify: `aiworker-server/src/main/java/com/aiworker/workflow/compiler/WorkflowParser.java`
- Modify: `aiworker-server/src/main/java/com/aiworker/workflow/compiler/WorkflowSchemaValidator.java`
- Create: `aiworker-server/src/main/java/com/aiworker/workflow/compiler/WorkflowDagValidator.java`
- Modify: `aiworker-server/src/main/java/com/aiworker/workflow/compiler/WorkflowCompiler.java`
- Modify: `aiworker-server/src/main/java/com/aiworker/workflow/compiler/OutputContentTypeChecker.java`
- Modify: `aiworker-server/src/main/java/com/aiworker/workflow/compiler/WorkflowAclValidator.java`
- Test: `aiworker-server/src/test/java/com/aiworker/workflow/compiler/WorkflowDagCompilerTest.java`

**Interfaces:**
- Consumes: Task 1 的 `WorkflowGraph(...edges)`、`WorkflowEdge`、`NodeKind`、`ReworkPolicy`、新 `StepMode`。
- Produces: `WorkflowDagValidator.validate(WorkflowGraph graph): List<CompileError>`。
- Produces: `WorkflowParser.parse(String json): WorkflowGraph` 在 `schemaVersion="2.0"` 时解析 `edges/nodeKind/reworkPolicy`；v1 遇到 v2 字段直接抛 `WorkflowParseException`。
- Produces: `WorkflowCompiler` 仅在 v2 调用 `WorkflowDagValidator`，并让 `OutputContentTypeChecker` 检查所有 `CONDITIONAL` 边表达式。

- [ ] **Step 1：编写失败测试**

```java
package com.aiworker.workflow.compiler;

import com.aiworker.workflow.compiler.ir.WorkflowGraph;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class WorkflowDagCompilerTest {
    private final WorkflowParser parser = new WorkflowParser(new com.fasterxml.jackson.databind.ObjectMapper());

    @Test
    void parsesV2AndRejectsCyclesAndUnknownReferences() {
        WorkflowGraph graph = parser.parse("""
                {"schemaVersion":"2.0","steps":[
                  {"name":"a","mode":{"type":"agent"},"agentName":"agent-a"},
                  {"name":"b","mode":{"type":"script","command":"echo b"},"reworkPolicy":"targeted_fix"}],
                 "edges":[{"from":"a","to":"b","kind":"success"},
                          {"from":"b","to":"a","kind":"failure"}]}
                """);
        assertTrue(new WorkflowDagValidator().validate(graph).stream()
                .anyMatch(e -> e.code().equals("dag.cycle")));

        WorkflowGraph unknown = parser.parse("""
                {"schemaVersion":"2.0","steps":[{"name":"a","mode":{"type":"agent"}}],
                 "edges":[{"from":"missing","to":"a","kind":"success"}]}
                """);
        assertTrue(new WorkflowDagValidator().validate(unknown).stream()
                .anyMatch(e -> e.code().equals("dag.edge_unknown_node")));
    }

    @Test
    void v1RejectsV2FieldsInsteadOfIgnoringThem() {
        assertThrows(WorkflowParseException.class, () -> parser.parse("""
                {"schemaVersion":"1.0","steps":[{"name":"a","mode":{"type":"sequential"}}],
                 "edges":[{"from":"a","to":"a","kind":"success"}]}
                """));
    }
}
```

- [ ] **Step 2：运行并确认失败**

Run: `mvn -pl aiworker-server -Dtest=WorkflowDagCompilerTest test`

Expected: 编译失败，`cannot find symbol WorkflowDagValidator`。若测试类已存在，则必须因缺少 `dag.cycle` 断言而失败。

- [ ] **Step 3：最小实现**

`WorkflowParser` 在读取根节点后执行：

```java
boolean v2 = "2.0".equals(schemaVersion);
if (root.has("edges") && !v2) throw new WorkflowParseException("edges are only supported in schemaVersion 2.0");
List<WorkflowEdge> edges = v2 ? parseEdges(root.get("edges")) : List.of();
```

`parseEdges` 要求数组，每项 `from/to` 为非空字符串，`kind` 只能是 `success/failure/conditional`；`CONDITIONAL` 必须有非空 `expression`，其他 kind 的 expression 必须为空。`parseStep` 仅在 v2 读取 `nodeKind`（枚举大小写不敏感）和 `reworkPolicy`（`targeted_fix/full_redo`）；缺少 `nodeKind` 时从 mode 推导：`agent→AGENT`、`team→TEAM`、`script→SCRIPT`、`approval→APPROVAL`、`sop→SOP`。`parseMode` 新增五个 type 分支，旧分支行为不变。

`WorkflowDagValidator` 精确规则：

1. v2 至少一条 `SUCCESS` 或 `CONDITIONAL` 边；空图报 `dag.no_edges`。
2. 建 name→index 映射；重名交给现有 validator，这里遇到重名报 `dag.duplicate_node`。
3. 边两端必须存在，否则 `dag.edge_unknown_node`；同端同 kind 同 expression 报 `dag.duplicate_edge`。
4. `FAILURE` 边不得与 `CONDITIONAL` 共用同一 from；`CONDITIONAL` 不得引用 `FAILURE` 专属变量。
5. `rejectTo` 在 v2 可引用任意非自身节点，但必须存在从 rejectTo 到当前节点的可达路径；否则 `dag.reject_to_unreachable`。
6. `reworkPolicy` 非空时 `rejectTo` 和 `maxReworks` 必须非空；`maxReworks` 默认 1，`maxAttempts` 默认 1，仍受 1–20 限制。
7. 节点策略：`team` 的 teamId 必须为正；`script` command 非空且不得包含 `sudo`；`approval` 至少一个 channel；`sop` sopCode 非空；mode 与 nodeKind 不一致报 `dag.node_kind_mismatch`。
8. 用三色 DFS 检测所有边的环，报 `dag.cycle` 并附环路名称；不得只检测 success 边。
9. v2 禁止旧 `fan_out/collect` mode，报 `dag.legacy_fan_out_forbidden`；并行由多条显式边表达。

`WorkflowCompiler.compile` 在 graph 为 v2 时加入 DagValidator 结果。`OutputContentTypeChecker` 把 `graph.edges()` 中 kind 为 `CONDITIONAL` 的 expression 加入与现有 conditional mode 相同的语法/变量检查；未知输出变量沿用现有错误码。`WorkflowAclValidator` 对 `TEAM` 调 `TeamService.getTeam(teamId, workspaceId)`，对 `SOP` 按 sopCode 查询当前 workspace 的 SOP 权限；不存在或跨租户返回 compile error，不继续运行。

- [ ] **Step 4：验证通过**

Run: `mvn -pl aiworker-server -Dtest=WorkflowDagCompilerTest,WorkflowParserTest,WorkflowSchemaValidatorTest,WorkflowCompilerTest,OutputContentTypeCheckerTest,WorkflowAclValidatorTest test`

Expected: PASS，退出码 0。

- [ ] **Step 5：fail-closed 门禁**

通过标准：v1 含 edges 被拒绝；v2 无显式边被拒绝；未知引用、重复边、完整环（包括 failure/conditional 环）、不可达 rejectTo、非法表达式、mode/nodeKind 不匹配、跨租户 team/SOP 均在编译期失败；v1 七种 mode 测试保持原样通过。

---

### Task 3：V203 三方言迁移与事件/attempt 持久化

**Files:**
- Create: `aiworker-server/src/main/resources/db/migration/h2/V203__workflow_dag_runtime.sql`
- Create: `aiworker-server/src/main/resources/db/migration/mysql/V203__workflow_dag_runtime.sql`
- Create: `aiworker-server/src/main/resources/db/migration/kingbase/V203__workflow_dag_runtime.sql`
- Create: `aiworker-server/src/main/java/com/aiworker/workflow/model/WorkflowRunEventEntity.java`
- Create: `aiworker-server/src/main/java/com/aiworker/workflow/model/WorkflowDagAttemptEntity.java`
- Modify: `aiworker-server/src/main/java/com/aiworker/workflow/model/WorkflowRunEntity.java`
- Modify: `aiworker-server/src/main/java/com/aiworker/workflow/model/WorkflowRunStepEntity.java`
- Modify: `aiworker-server/src/main/java/com/aiworker/workflow/model/WorkflowRunPauseEntity.java`（新增 `attemptNo/reworkNo`；保留原有 `LocalDateTime` 类型）
- Create: `aiworker-server/src/main/java/com/aiworker/workflow/repository/WorkflowRunEventMapper.java`
- Create: `aiworker-server/src/main/java/com/aiworker/workflow/repository/WorkflowDagAttemptMapper.java`
- Modify: `aiworker-server/src/main/java/com/aiworker/workflow/repository/WorkflowRunMapper.java`
- Test: `aiworker-server/src/test/java/com/aiworker/workflow/WorkflowDagSchemaSmokeTest.java`

**Interfaces:**
- Produces: `WorkflowRunEntity` 新字段 `String runtimeVersion, String snapshotRef, String leaseOwner, Instant leaseExpiresAt, long leaseGeneration, long eventSeq`（对应 getter/setter）。
- Produces: `WorkflowRunStepEntity` 新字段 `Integer attemptNo, Integer reworkNo, String nodeKind, Long generation`。
- Produces: `WorkflowRunEventEntity` 字段 `Long id, Long runId, Long workspaceId, long eventSeq, String eventId, String eventType, String nodeName, String payloadJson, Instant createdAt`。
- Produces: `WorkflowDagAttemptEntity` 字段 `Long id, Long runId, Long workspaceId, String nodeName, int attemptNo, int reworkNo, String dispatchKey, String state, Long generation, String inputRef, String outputRef, String errorMessage, Instant createdAt, Instant completedAt`。
- Produces: `WorkflowRunEventMapper.incrementEventSeqForUpdate(Long runId): int`；`WorkflowRunMapper.renewLease(Long runId, Long workspaceId, String owner, long generation, Instant now, Instant expiresAt): int`；`claimExpiredLease(Long runId, Long workspaceId, String newOwner, long expectedGeneration, Instant now, Instant expiresAt): int`。

- [ ] **Step 1：编写失败测试**

```java
package com.aiworker.workflow;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import com.aiworker.aiworkerApplication;
import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(classes = aiworkerApplication.class, webEnvironment = SpringBootTest.WebEnvironment.NONE)
@TestPropertySource(properties = {
    "spring.datasource.url=jdbc:h2:mem:dag_schema_${random.uuid};MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
    "spring.ai.dashscope.api-key=test-key", "spring.main.web-application-type=none"
})
class WorkflowDagSchemaSmokeTest {
    @Autowired JdbcTemplate jdbc;
    @Autowired WorkflowRunMapper runs;
    @Autowired WorkflowRunEventMapper events;
    @Autowired WorkflowDagAttemptMapper attempts;

    @Test
    void v203CreatesRuntimeColumnsAndUniqueIndexes() {
        assertEquals(1, jdbc.queryForObject("""
            SELECT COUNT(*) FROM information_schema.columns
            WHERE table_name='aiworker_workflow_run' AND column_name='snapshot_ref'
            """, Integer.class));
        assertEquals(1, jdbc.queryForObject("""
            SELECT COUNT(*) FROM information_schema.columns
            WHERE table_name='aiworker_workflow_run' AND column_name='lease_generation'
            """, Integer.class));
        assertNotNull(events);
        assertNotNull(attempts);
        assertNotNull(runs);
    }
}
```

- [ ] **Step 2：运行并确认失败**

Run: `mvn -pl aiworker-server -Dtest=WorkflowDagSchemaSmokeTest test`

Expected: 测试失败，`snapshot_ref` 列不存在，返回计数 0；如果新 mapper 尚不存在则先出现编译红灯，仍需实现后再运行到列断言。

- [ ] **Step 3：精确迁移与实体**

H2 使用以下完整 SQL；MySQL/Kingbase 保持同名对象和列，只替换自增/时间/索引语法：

```sql
ALTER TABLE aiworker_workflow_run ADD COLUMN runtime_version VARCHAR(16);
ALTER TABLE aiworker_workflow_run ADD COLUMN snapshot_ref VARCHAR(512);
ALTER TABLE aiworker_workflow_run ADD COLUMN lease_owner VARCHAR(128);
ALTER TABLE aiworker_workflow_run ADD COLUMN lease_expires_at TIMESTAMP WITH TIME ZONE;
ALTER TABLE aiworker_workflow_run ADD COLUMN lease_generation BIGINT NOT NULL DEFAULT 0;
ALTER TABLE aiworker_workflow_run ADD COLUMN event_seq BIGINT NOT NULL DEFAULT 0;
ALTER TABLE aiworker_workflow_run_step ADD COLUMN attempt_no INTEGER;
ALTER TABLE aiworker_workflow_run_step ADD COLUMN rework_no INTEGER;
ALTER TABLE aiworker_workflow_run_step ADD COLUMN node_kind VARCHAR(32);
ALTER TABLE aiworker_workflow_run_step ADD COLUMN generation BIGINT;
ALTER TABLE aiworker_workflow_run_pause ADD COLUMN attempt_no INTEGER;
ALTER TABLE aiworker_workflow_run_pause ADD COLUMN rework_no INTEGER;
DROP INDEX uk_workflow_pause_run_step;
CREATE UNIQUE INDEX uk_wf_pause_attempt ON aiworker_workflow_run_pause(run_id, step_id, attempt_no, rework_no);

CREATE TABLE aiworker_workflow_run_event (
  id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY,
  run_id BIGINT NOT NULL,
  workspace_id BIGINT NOT NULL,
  event_seq BIGINT NOT NULL,
  event_id VARCHAR(64) NOT NULL,
  event_type VARCHAR(64) NOT NULL,
  node_name VARCHAR(255),
  payload_json CLOB NOT NULL,
  created_at TIMESTAMP WITH TIME ZONE NOT NULL,
  CONSTRAINT uk_wf_event_run_seq UNIQUE (run_id, event_seq),
  CONSTRAINT uk_wf_event_event_id UNIQUE (event_id),
  CONSTRAINT fk_wf_event_run FOREIGN KEY (run_id) REFERENCES aiworker_workflow_run(id)
);
CREATE INDEX idx_wf_event_workspace_run ON aiworker_workflow_run_event(workspace_id, run_id, event_seq);

CREATE TABLE aiworker_workflow_dag_attempt (
  id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY,
  run_id BIGINT NOT NULL,
  workspace_id BIGINT NOT NULL,
  node_name VARCHAR(255) NOT NULL,
  attempt_no INTEGER NOT NULL,
  rework_no INTEGER NOT NULL,
  dispatch_key VARCHAR(255) NOT NULL,
  state VARCHAR(32) NOT NULL,
  generation BIGINT NOT NULL,
  input_ref VARCHAR(512),
  output_ref VARCHAR(512),
  error_message VARCHAR(2000),
  created_at TIMESTAMP WITH TIME ZONE NOT NULL,
  completed_at TIMESTAMP WITH TIME ZONE,
  CONSTRAINT uk_wf_attempt_dispatch UNIQUE (dispatch_key),
  CONSTRAINT uk_wf_attempt_logical UNIQUE (run_id, node_name, attempt_no, rework_no),
  CONSTRAINT fk_wf_attempt_run FOREIGN KEY (run_id) REFERENCES aiworker_workflow_run(id)
);
CREATE INDEX idx_wf_attempt_recovery ON aiworker_workflow_dag_attempt(run_id, state, generation);
```

三份 V203 都必须先删除 V96 的 `uk_workflow_pause_run_step`，再建立四列唯一索引：H2/Kingbase 用 `DROP INDEX uk_workflow_pause_run_step`，MySQL 用 `DROP INDEX uk_workflow_pause_run_step ON aiworker_workflow_run_pause`；否则同一审批节点在 rework 后无法再次暂停。旧暂停行的 `attempt_no/rework_no` 保持 NULL，由新唯一索引的 NULL 语义兼容；v2 新暂停行必须写入非 NULL 序号。

MySQL：`id BIGINT NOT NULL AUTO_INCREMENT`，`TIMESTAMP WITH TIME ZONE` 改 `DATETIME(6)`，`CLOB` 改 `JSON`，索引内联在 `CREATE TABLE` 中，表引擎 `InnoDB`、字符集沿用 V96。Kingbase：identity 改 `GENERATED ALWAYS AS IDENTITY`，`CLOB` 可保留，`CREATE INDEX` 独立执行；三份文件都不含 H2 专属 `MODE` 或 `IF EXISTS`。

实体使用 Lombok `@Data` 与项目 `@TableName`；本计划新增的 lease/event/attempt 时间字段统一使用 `Instant`，现有 pause 表时间字段继续使用 `LocalDateTime`，不得把两者混在同一字段中。`WorkflowRunMapper` 增加：

```java
@Update("UPDATE aiworker_workflow_run SET lease_expires_at=#{expiresAt} WHERE id=#{runId} AND workspace_id=#{workspaceId} AND lease_owner=#{owner} AND lease_generation=#{generation} AND state='running'")
int renewLease(Long runId, Long workspaceId, String owner, long generation,
               @Param("now") Instant now, @Param("expiresAt") Instant expiresAt);

@Update("UPDATE aiworker_workflow_run SET lease_owner=#{newOwner}, lease_expires_at=#{expiresAt}, lease_generation=lease_generation+1 WHERE id=#{runId} AND workspace_id=#{workspaceId} AND lease_generation=#{expectedGeneration} AND (lease_expires_at IS NULL OR lease_expires_at <= #{now})")
int claimExpiredLease(Long runId, Long workspaceId, String newOwner,
                      long expectedGeneration, Instant now, Instant expiresAt);
```

`@Param("now")` 在 XML/SQL 中显式使用，避免 Java 编译器未启用 `-parameters` 时参数名丢失；若项目 mapper 使用 `@Param`，为所有参数逐一标注。事件/attempt mapper 继承 `BaseMapper` 即可。

- [ ] **Step 4：验证通过**

Run: `mvn -pl aiworker-server -Dtest=WorkflowDagSchemaSmokeTest,WorkflowSchemaSmokeTest test`

Expected: PASS，退出码 0；旧 V96 数据仍可读取，新增 run 行的 `runtime_version` 为 NULL、`lease_generation/event_seq` 为 0。

- [ ] **Step 5：迁移门禁**

通过标准：H2 全量 Flyway 启动成功；三份 V203 的表、列、唯一约束和恢复索引一致；不得修改 V96；MySQL/Kingbase 语法通过对应 SQL 解析器或 DBA 只读审查，未实际连接生产库执行。

---

### Task 4：不可变运行快照与版本路由

**Files:**
- Create: `aiworker-server/src/main/java/com/aiworker/workflow/runtime/DagRunSnapshotService.java`
- Create: `aiworker-server/src/main/java/com/aiworker/workflow/runtime/DagRunSnapshot.java`
- Create: `aiworker-server/src/main/java/com/aiworker/workflow/runtime/SnapshotMismatchException.java`
- Create: `aiworker-server/src/main/java/com/aiworker/workflow/runtime/WorkflowRuntimeRouter.java`
- Create: `aiworker-server/src/main/java/com/aiworker/workflow/runtime/DagWorkflowRunner.java`（Task 4 仅占位，Task 12 替换）
- Modify: `aiworker-server/src/main/java/com/aiworker/workflow/runtime/WorkflowRunner.java`
- Modify: `aiworker-server/src/main/resources/application.yml`
- Test: `aiworker-server/src/test/java/com/aiworker/workflow/runtime/DagRunSnapshotServiceTest.java`
- Test: `aiworker-server/src/test/java/com/aiworker/workflow/runtime/WorkflowRuntimeRouterTest.java`

**Interfaces:**
- Produces: `record DagRunSnapshot(String runtimeVersion, String schemaVersion, String graphJson, Map<String,Object> inputs, long workspaceId, long workflowId, long revisionId)`。
- Produces: `DagRunSnapshotService.capture(WorkflowGraph graph, WorkflowRunRequest request, ObjectMapper mapper): DagRunSnapshot`（纯函数）。
- Produces: `DagRunSnapshotService.store(DagRunSnapshot snapshot, PayloadStore payloadStore): String`。
- Produces: `DagRunSnapshotService.load(WorkflowRunEntity run, PayloadStore payloadStore, ObjectMapper mapper): DagRunSnapshot`；workspace/revision/runtimeVersion 不匹配抛 `SnapshotMismatchException`。
- Produces: `DagRunSnapshotService.validate(WorkflowRunEntity run, DagRunSnapshot snapshot): void`，供纯单元测试和 load 共用。
- Produces: `WorkflowRuntimeRouter.shouldUseDag(WorkflowGraph graph, boolean enabled): boolean`；`shouldUseDag(WorkflowRunEntity run)`。

- [ ] **Step 1：编写失败测试**

```java
package com.aiworker.workflow.runtime;

import com.aiworker.workflow.compiler.WorkflowParser;
import com.aiworker.workflow.model.WorkflowRunEntity;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;

class DagRunSnapshotServiceTest {
    private final ObjectMapper mapper = new ObjectMapper();
    private final WorkflowParser parser = new WorkflowParser(mapper);

    @Test
    void snapshotRoundTripsInputsAndRejectsCrossWorkspaceLoad() throws Exception {
        WorkflowGraph graph = parser.parse("""
            {"schemaVersion":"2.0","steps":[{"name":"a","mode":{"type":"script","command":"echo a"}}],
             "edges":[{"from":"a","to":"a","kind":"conditional","expression":"true"}]}
            """);
        DagRunSnapshot snapshot = new DagRunSnapshotService()
                .capture(graph, new WorkflowRunRequest(7L, 8L, 99L, "manual", Map.of("id", "x")), mapper);
        DagRunSnapshot restored = new DagRunSnapshotService()
                .restore(mapper.writeValueAsString(snapshot), DagRunSnapshot.class, mapper);
        assertEquals(Map.of("id", "x"), restored.inputs());
        assertEquals("2.0", restored.schemaVersion());

        WorkflowRunEntity foreign = new WorkflowRunEntity();
        foreign.setWorkspaceId(100L);
        assertThrows(SnapshotMismatchException.class, () -> new DagRunSnapshotService()
                .validate(foreign, snapshot));
    }

    @Test
    void disabledFlagAndV1KeepLegacyRoute() {
        var graph = parser.parse("{\"schemaVersion\":\"1.0\",\"steps\":[]}");
        assertFalse(new WorkflowRuntimeRouter().shouldUseDag(graph, true));
        assertTrue(new WorkflowRuntimeRouter().shouldUseDag(
                parser.parse("{\"schemaVersion\":\"2.0\",\"steps\":[]}"), false) == false);
    }
}
```

- [ ] **Step 2：运行并确认失败**

Run: `mvn -pl aiworker-server -Dtest=DagRunSnapshotServiceTest,WorkflowRuntimeRouterTest test`

Expected: 编译失败，缺少 `DagRunSnapshotService/DagRunSnapshot/WorkflowRuntimeRouter/SnapshotMismatchException`。

- [ ] **Step 3：最小实现**

```java
public record DagRunSnapshot(String runtimeVersion, String schemaVersion, String graphJson,
                             Map<String, Object> inputs, long workspaceId,
                             long workflowId, long revisionId) {
    public DagRunSnapshot { inputs = inputs == null ? Map.of() : Map.copyOf(inputs); }
}
```

`capture` 使用 mapper 序列化 graph，写入 `runtimeVersion="dag-v2"`、原 schemaVersion、request 的身份和输入。`store` 把 snapshot 作为 JSON 存入 workspace 对应的 PayloadStore 并返回 URI。`load` 读取 snapshotRef，反序列化后逐项比较 run 的 workspaceId/workflowId/revisionId/runtimeVersion；任何不一致抛 `SnapshotMismatchException`，错误消息含字段名但不含 payload 内容。`restore` 是包内可测的反序列化辅助方法。

`WorkflowRuntimeRouter` 规则：

```java
public boolean shouldUseDag(WorkflowGraph graph, boolean enabled) {
    return enabled && "2.0".equals(graph.schemaVersion());
}
public boolean shouldUseDag(WorkflowRunEntity run) {
    return "dag-v2".equals(run.getRuntimeVersion());
}
```

`WorkflowRunner.run` 在最前面插入路由：v2 且开关启用时直接调用 `DagWorkflowRunner.run(graph, request)`（与 Task 12 的签名一致），由 DAG runner 负责创建 run 行、写 initialInputRef 和 snapshotRef；v1 进入原 `executeFromIndex`。Task 4 先创建仅有 `run(WorkflowGraph, WorkflowRunRequest)` 签名、调用时抛 `UnsupportedOperationException("DAG runtime is not installed")` 的骨架，Task 12 替换主体；除专门的路由骨架测试外不得依赖该占位实现。v2 关闭开关时 fail-closed 抛 `IllegalStateException("DAG runtime is disabled for schemaVersion 2.0")`，绝不调用线性执行器或在数据库创建 run 行。

- [ ] **Step 4：验证通过**

Run: `mvn -pl aiworker-server -Dtest=DagRunSnapshotServiceTest,WorkflowRuntimeRouterTest,WorkflowRunnerIntegrationTest,WorkflowControllerTest test`

Expected: PASS，退出码 0；v1 runner 集成测试不经过 DAG 骨架。

- [ ] **Step 5：快照门禁**

通过标准：快照包含完整 graph JSON 和输入，后续修改 workflow/revision 不影响已存快照；跨 workspace、跨 revision、错误 runtimeVersion 均拒绝加载；关闭开关时 v2 被拒绝，v1 行为不变。

---

### Task 5：权威 append-only 事件日志与确定序号

**Files:**
- Create: `aiworker-server/src/main/java/com/aiworker/workflow/runtime/WorkflowEvent.java`
- Create: `aiworker-server/src/main/java/com/aiworker/workflow/runtime/WorkflowEventService.java`
- Create: `aiworker-server/src/main/java/com/aiworker/workflow/runtime/WorkflowEventAppendOnlyTrigger.java`
- Create: `aiworker-server/src/main/resources/db/migration/{h2,mysql,kingbase}/V204__workflow_event_append_only.sql`
- Modify: `aiworker-server/src/main/java/com/aiworker/workflow/repository/WorkflowRunEventMapper.java`
- Modify: `aiworker-server/src/main/java/com/aiworker/workflow/model/WorkflowRunEventEntity.java`
- Test: `aiworker-server/src/test/java/com/aiworker/workflow/runtime/WorkflowEventServiceTest.java`

**Interfaces:**
- Produces: `record WorkflowEvent(long runId, long workspaceId, long eventSeq, String eventId, String eventType, String nodeName, Map<String,Object> payload, Instant createdAt)`。
- Produces: `WorkflowEventService.append(long runId, long workspaceId, String eventType, String nodeName, Map<String,Object> payload): WorkflowEvent`。
- Produces: `WorkflowEventService.appendOnce(long runId, long workspaceId, String eventId, String eventType, String nodeName, Map<String,Object> payload): WorkflowEvent`。
- Produces: `WorkflowEventService.list(long runId, long workspaceId): List<WorkflowEvent>`。

- [ ] **Step 1：编写失败测试**

```java
package com.aiworker.workflow.runtime;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import com.aiworker.aiworkerApplication;
import com.aiworker.workflow.model.WorkflowRunEntity;
import com.aiworker.workflow.repository.WorkflowRunMapper;
import java.time.Instant;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(classes = aiworkerApplication.class, webEnvironment = SpringBootTest.WebEnvironment.NONE)
@TestPropertySource(properties = {
    "spring.datasource.url=jdbc:h2:mem:dag_events_${random.uuid};MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
    "spring.ai.dashscope.api-key=test-key", "spring.main.web-application-type=none"
})
class WorkflowEventServiceTest {
    @Autowired WorkflowEventService service;
    @Autowired WorkflowRunMapper runs;
    @Autowired JdbcTemplate jdbc;

    @Test
    void sequencesAreGapFreeAndAppendOnceIsIdempotent() {
        WorkflowRunEntity run = new WorkflowRunEntity();
        run.setWorkflowId(1L); run.setRevisionId(1L); run.setWorkspaceId(99L);
        run.setState("running"); run.setTriggeredBy("test"); runs.insert(run);
        service.append(run.getId(), 99L, "run_started", null, Map.of("v", 1));
        service.appendOnce(run.getId(), 99L, "event-a", "node_succeeded", "a", Map.of("v", 2));
        service.appendOnce(run.getId(), 99L, "event-a", "node_succeeded", "a", Map.of("v", 2));
        var events = service.list(run.getId(), 99L);
        assertEquals(2, events.size());
        assertEquals(1, events.get(0).eventSeq());
        assertEquals(2, events.get(1).eventSeq());
        assertThrows(UnsupportedOperationException.class, () -> service.list(run.getId(), 99L).clear());
    }
}
```

- [ ] **Step 2：运行并确认失败**

Run: `mvn -pl aiworker-server -Dtest=WorkflowEventServiceTest test`

Expected: 编译失败，缺少 `WorkflowEventService/WorkflowEvent`。

- [ ] **Step 3：最小实现**

`append` 在 `@Transactional` 中调用 `incrementEventSeqForUpdate(runId, workspaceId)`（`UPDATE ... SET event_seq=event_seq+1 WHERE id=#{runId} AND workspace_id=#{workspaceId}`），影响行不是 1 则抛带 runId/workspaceId 的 `IllegalStateException`；重新查询 run 获得新序号，使用 UUID 去掉连字符作为 eventId，mapper 写入 JSON payload。事件时间统一截断到微秒，避免 H2/MySQL/Kingbase 读回精度导致首次 append 与重放返回值不等。`appendOnce` 必须在同一个事务内先按 runId+workspaceId 锁定 run 行，再按 runId+workspaceId+eventId 查询并返回已有事件；只有查询不存在时才调用内部 append。这样并发相同 eventId 会串行落在同一 run 行锁后，第二个请求看到已存在事件，不会先消耗 eventSeq 再冲突。eventId 是全局唯一键，跨 run 竞争导致的 `DuplicateKeyException` 必须转成 `IllegalStateException` 并回退整个事务，不得把其他 run/workspace 的 eventId 当作当前事件返回，也不得在 Kingbase 已中止的事务内重查。

`list` 使用 workspaceId+runId 过滤并按 eventSeq 升序；返回不可变 List。新增数据库触发器禁止 UPDATE/DELETE 事件行：H2/Kingbase 使用项目已有的触发器写法，MySQL 使用 `BEFORE UPDATE` 和 `BEFORE DELETE ... SIGNAL SQLSTATE '45000'`；若目标数据库策略不允许触发器，则 service 不提供修改/删除方法，并由 smoke test 验证唯一约束和应用层只追加契约。`append` 的 eventSeq 通过行锁串行化，不能使用 `SELECT MAX(event_seq)+1`。
- [ ] **Step 4：验证通过**

Run: `mvn -pl aiworker-server -Dtest=WorkflowEventServiceTest,WorkflowDagSchemaSmokeTest test`

Expected: PASS，退出码 0；并发测试额外启动 8 个虚拟线程各 append 一次，最终序号为 1–9 且无重复。

- [ ] **Step 5：事件门禁**

通过标准：序号从 1 开始连续；相同 eventId 重放返回同一事件；跨租户 append/list 失败；事件不能更新或删除；payload 只含白名单字段，不写完整 prompt 或凭证。

---

### Task 6：workflow lease、心跳、generation fencing

**Files:**
- Create: `aiworker-server/src/main/java/com/aiworker/workflow/runtime/WorkflowLeaseService.java`
- Create: `aiworker-server/src/main/java/com/aiworker/workflow/runtime/LeaseLostException.java`
- Modify: `aiworker-server/src/main/java/com/aiworker/workflow/repository/WorkflowRunMapper.java`
- Test: `aiworker-server/src/test/java/com/aiworker/workflow/runtime/WorkflowLeaseServiceTest.java`

**Interfaces:**
- Produces: `record WorkflowLease(long runId, long workspaceId, String owner, long generation, Instant expiresAt)`。
- Produces: `WorkflowLeaseService.acquire(WorkflowRunEntity run, String owner, Instant now): WorkflowLease`。
- Produces: `WorkflowLeaseService.renew(WorkflowLease lease, Instant now): WorkflowLease`。
- Produces: `WorkflowLeaseService.release(WorkflowLease lease): void`。
- Produces: `WorkflowLeaseService.requireCurrent(WorkflowLease lease): void`。
- Produces: `WorkflowLeaseService.isCurrent(WorkflowLease lease): boolean`。

- [ ] **Step 1：编写失败测试**

```java
package com.aiworker.workflow.runtime;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import com.aiworker.aiworkerApplication;
import com.aiworker.workflow.model.WorkflowRunEntity;
import com.aiworker.workflow.repository.WorkflowRunMapper;
import java.time.Instant;
import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(classes = aiworkerApplication.class, webEnvironment = SpringBootTest.WebEnvironment.NONE)
@TestPropertySource(properties = {
    "spring.datasource.url=jdbc:h2:mem:dag_lease_${random.uuid};MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
    "spring.ai.dashscope.api-key=test-key", "spring.main.web-application-type=none"
})
class WorkflowLeaseServiceTest {
    @Autowired WorkflowLeaseService service;
    @Autowired WorkflowRunMapper runs;
    @Autowired JdbcTemplate jdbc;

    @Test
    void expiredLeaseCanBeTakenAndOldGenerationCannotWrite() {
        WorkflowRunEntity run = new WorkflowRunEntity();
        run.setWorkflowId(1L); run.setRevisionId(1L); run.setWorkspaceId(99L);
        run.setState("running"); run.setTriggeredBy("test"); runs.insert(run);
        Instant now = Instant.parse("2026-12-02T00:00:00Z");
        WorkflowLease oldLease = service.acquire(run, "old", now);
        jdbc.update("UPDATE aiworker_workflow_run SET lease_expires_at=? WHERE id=?",
                java.sql.Timestamp.from(now.minusSeconds(1)), run.getId());
        WorkflowLease newLease = service.acquire(run, "new", now.plusSeconds(2));
        assertEquals(oldLease.generation() + 1, newLease.generation());
        assertThrows(LeaseLostException.class, () -> service.requireCurrent(oldLease));
        assertTrue(service.isCurrent(newLease));
    }
}
```

- [ ] **Step 2：运行并确认失败**

Run: `mvn -pl aiworker-server -Dtest=WorkflowLeaseServiceTest test`

Expected: 编译失败，缺少 `WorkflowLeaseService/WorkflowLease/LeaseLostException`。

- [ ] **Step 3：最小实现**

`acquire` 读取最新 run 行并校验 workspace/state。若租约有效且 owner 不同，抛 `LeaseBusyException`；同一 owner 重复 acquire 返回同代租约。无租约或已过期时调用 `claimExpiredLease`，影响行不是 1 则重读并抛 `LeaseBusyException`；成功返回 generation+1。首次无租约使用 expectedGeneration=0 且 `lease_expires_at IS NULL` 的条件更新。

`renew` 调用带 owner+generation+workspace 条件的 `renewLease`；影响行不是 1 抛 `LeaseLostException`。`release` 使用 `UPDATE ... SET lease_owner=NULL, lease_expires_at=NULL WHERE ... generation=...`。`requireCurrent` 读取 run 并比较 workspace、owner、generation、state=running、expiresAt>now；任一不符抛 `LeaseLostException`。所有对外写步骤（step、event、attempt、pause、completion）必须通过统一的 generation-guarded mapper 条件；Task 12 不得绕过。

心跳由 Task 12 的执行线程按 lease 时长的三分之一调度，`finally` 中取消；租约默认 30 秒，可由 `aiworker.workflow.dag-runtime.lease-seconds` 配置且测试注入 1 秒。禁止在数据库事务持有期间执行 agent/script。

- [ ] **Step 4：验证通过**

Run: `mvn -pl aiworker-server -Dtest=WorkflowLeaseServiceTest,WorkflowDagSchemaSmokeTest test`

Expected: PASS，退出码 0。

- [ ] **Step 5：fencing 门禁**

通过标准：旧 owner 不能 renew/release/写状态；过期后新 owner 得到更高 generation；同一 owner 幂等 acquire 不增加 generation；跨租户 acquire 被拒绝；测试使用固定 Instant，无 sleep 竞态。

---

### Task 7：纯 ready-node 调度器与确定性并行汇合

**Files:**
- Create: `aiworker-server/src/main/java/com/aiworker/workflow/runtime/DagNodeStatus.java`
- Create: `aiworker-server/src/main/java/com/aiworker/workflow/runtime/DagDecision.java`
- Create: `aiworker-server/src/main/java/com/aiworker/workflow/runtime/DagScheduler.java`
- Test: `aiworker-server/src/test/java/com/aiworker/workflow/runtime/DagSchedulerTest.java`

**Interfaces:**
- Produces: `enum DagNodeStatus { PENDING, RUNNING, SUCCEEDED, SKIPPED, FAILED, PAUSED }`。
- Produces: `record DagDecision(List<String> ready, Set<String> skipped, boolean runSucceeded)`。
- Produces: `DagScheduler.decide(WorkflowGraph graph, Map<String,DagNodeStatus> statuses): DagDecision`。
- 约定：缺省状态为 PENDING；ready 按 step 在 graph 中的原始索引升序；所有节点终态且至少一个成功节点时 runSucceeded=true；无 ready 且仍有 PENDING/RUNNING/PAUSED 时 runSucceeded=false。

- [ ] **Step 1：编写失败测试**

```java
package com.aiworker.workflow.runtime;

import com.aiworker.workflow.compiler.WorkflowParser;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class DagSchedulerTest {
    private final WorkflowParser parser = new WorkflowParser(new com.fasterxml.jackson.databind.ObjectMapper());

    @Test
    void diamondWaitsForBothBranchesAndJoinUsesOriginalStepOrder() {
        var graph = parser.parse("""
            {"schemaVersion":"2.0","steps":[
              {"name":"join","mode":{"type":"agent"}},
              {"name":"root","mode":{"type":"agent"}},
              {"name":"right","mode":{"type":"agent"}},
              {"name":"left","mode":{"type":"agent"}}],
             "edges":[{"from":"root","to":"right","kind":"success"},
                      {"from":"root","to":"left","kind":"success"},
                      {"from":"left","to":"join","kind":"success"},
                      {"from":"right","to":"join","kind":"success"}]}
            """);
        var scheduler = new DagScheduler();
        Map<String,DagNodeStatus> states = new HashMap<>();
        states.put("root", DagNodeStatus.SUCCEEDED);
        assertEquals(List.of("right", "left"), scheduler.decide(graph, states).ready());
        states.put("left", DagNodeStatus.SUCCEEDED);
        assertTrue(scheduler.decide(graph, states).ready().isEmpty());
        states.put("right", DagNodeStatus.SUCCEEDED);
        assertEquals(List.of("join"), scheduler.decide(graph, states).ready());
        states.put("join", DagNodeStatus.SUCCEEDED);
        assertTrue(scheduler.decide(graph, states).runSucceeded());
    }
}
```

- [ ] **Step 2：运行并确认失败**

Run: `mvn -pl aiworker-server -Dtest=DagSchedulerTest test`

Expected: 编译失败，缺少 `DagScheduler/DagNodeStatus/DagDecision`。

- [ ] **Step 3：最小实现**

`decide` 只接收 graph 和状态快照，不访问数据库、线程或时间。先按 graph.steps 顺序遍历 PENDING 节点；对每个节点检查所有 `SUCCESS` 入边：只有所有 from 状态为 SUCCEEDED 才 ready。只要有入边来源仍为 PENDING/RUNNING/PAUSED，则不是 ready；来源 FAILED 且没有 FAILURE 路由时，本节点及后代标记 SKIPPED（Task 8 扩展规则）。每个节点只处理一次，避免重复加入 ready。对 ready 节点按原索引排序。

runSucceeded 的定义：所有节点均为终态（SUCCEEDED/SKIPPED/FAILED），无 FAILED，且至少一个 SUCCEEDED。`DagDecision` 构造器对 ready/skipped 做 `List.copyOf/Set.copyOf`。本任务先支持 success join；条件/失败路由由 Task 8 替换入边判定，本任务不包含条件分支。

- [ ] **Step 4：验证通过**

Run: `mvn -pl aiworker-server -Dtest=DagSchedulerTest,WorkflowGraphV2Test test`

Expected: PASS，退出码 0。

- [ ] **Step 5：调度门禁**

通过标准：root 先执行；left/right 可同时 ready；join 必须等待全部 success 入边；ready 顺序只由原 stepIndex 决定，与 Map 迭代顺序、线程完成顺序无关；无环编译后的图不会死锁。

---

### Task 8：条件边、失败路径与汇合确定性

**Files:**
- Modify: `aiworker-server/src/main/java/com/aiworker/workflow/runtime/DagScheduler.java`
- Create: `aiworker-server/src/main/java/com/aiworker/workflow/runtime/DagEdgeEvaluator.java`
- Test: `aiworker-server/src/test/java/com/aiworker/workflow/runtime/DagEdgeRoutingTest.java`

**Interfaces:**
- Produces: `DagEdgeEvaluator()` 无参构造器；`DagEdgeEvaluator.matches(WorkflowEdge edge, Map<String,Object> outputs): boolean`。
- Produces: `DagScheduler.decide(WorkflowGraph graph, Map<String,DagNodeStatus> statuses, Map<String,Object> outputs): DagDecision`，保留 Task 7 的二参数重载。
- Produces: `DagScheduler.selectedSuccessors(WorkflowGraph graph, String from, DagNodeStatus status, Map<String,Object> outputs): Set<String>`。

- [ ] **Step 1：编写失败测试**

```java
package com.aiworker.workflow.runtime;

import com.aiworker.workflow.compiler.WorkflowParser;
import com.aiworker.workflow.compiler.ir.*;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class DagEdgeRoutingTest {
    private final WorkflowParser parser = new WorkflowParser(new com.fasterxml.jackson.databind.ObjectMapper());

    @Test
    void falseConditionalSkipsBranchAndFailureUsesRecoveryNode() {
        var graph = parser.parse("""
            {"schemaVersion":"2.0","steps":[
              {"name":"a","mode":{"type":"agent"}},
              {"name":"yes","mode":{"type":"agent"}},
              {"name":"recover","mode":{"type":"agent"}},
              {"name":"join","mode":{"type":"agent"}}],
             "edges":[{"from":"a","to":"yes","kind":"conditional","expression":"{{ outputs.ok }}"},
                      {"from":"a","to":"recover","kind":"failure"},
                      {"from":"yes","to":"join","kind":"success"},
                      {"from":"recover","to":"join","kind":"success"}]}
            """);
        var scheduler = new DagScheduler();
        var states = new HashMap<String,DagNodeStatus>();
        states.put("a", DagNodeStatus.SUCCEEDED);
        var decision = scheduler.decide(graph, states, Map.of("ok", false));
        assertEquals(Set.of("yes", "recover"), decision.skipped());
        assertTrue(decision.ready().isEmpty());

        states.clear(); states.put("a", DagNodeStatus.FAILED);
        decision = scheduler.decide(graph, states, Map.of());
        assertEquals(List.of("recover"), decision.ready());
        assertTrue(decision.skipped().contains("yes"));
    }

    @Test
    void conditionalExpressionFailureIsNotSilentlyFalse() {
        var edge = new WorkflowEdge("a", "b", EdgeKind.CONDITIONAL, "{{ outputs.missing.value }}");
        assertThrows(IllegalStateException.class,
                () -> new DagEdgeEvaluator().matches(edge, Map.of()));
    }
}
```

- [ ] **Step 2：运行并确认失败**

Run: `mvn -pl aiworker-server -Dtest=DagEdgeRoutingTest test`

Expected: 编译失败，缺少 `DagEdgeEvaluator` 和三参数 `decide`。

- [ ] **Step 3：最小实现**

`DagEdgeEvaluator` 无参构造器创建 `PebbleSubsetEvaluator`；`matches` 对 SUCCESS 返回 true、对 FAILURE 返回 false、对 CONDITIONAL 调用 `parseExpression(edge.expression())`，先 `evaluateAsString(compiled, Map.of("outputs", outputs)).trim()`，仅接受忽略大小写的 `true/false`，再返回对应 Boolean。渲染结果不是严格 `true/false`、表达式抛异常或 outputs 缺少必要字段时抛 `IllegalStateException("conditional edge evaluation failed: " + edge)`；不得 catch 后返回 false。

`selectedSuccessors`：节点 SUCCEEDED 时返回所有 SUCCESS 边，以及表达式为 true 的 CONDITIONAL 边；FAILED 时只返回 FAILURE 边；其他状态返回空集。`decide` 对每个 PENDING 节点检查所有入边：若至少一条入边被选中，且每条“非 failure 依赖”已 SUCCEEDED/SKIPPED，则 ready；若所有前驱终态但没有任何入边被选中，则 SKIPPED。join 的所有普通入边必须终态，避免一个分支完成后立即释放 join。failure 路径只跟随 FAILURE 边，不触发 success/conditional 边。二参数重载使用空 outputs，仅允许不含 conditional 的图，否则抛 `IllegalArgumentException`。

- [ ] **Step 4：验证通过**

Run: `mvn -pl aiworker-server -Dtest=DagEdgeRoutingTest,DagSchedulerTest,WorkflowDagCompilerTest test`

Expected: PASS，退出码 0。

- [ ] **Step 5：路由门禁**

通过标准：false conditional 明确跳过目标，不执行；表达式错误 fail-closed；failure 边只处理失败；join 等待所有前驱终态；没有出路的节点按显式终态处理，不默认串联。

---

### Task 9：节点适配器边界与 agent/team 节点

**Files:**
- Create: `aiworker-server/src/main/java/com/aiworker/workflow/runtime/DagNodeAdapter.java`
- Create: `aiworker-server/src/main/java/com/aiworker/workflow/runtime/DagNodeAdapterRegistry.java`
- Create: `aiworker-server/src/main/java/com/aiworker/workflow/runtime/TeamWorkflowPort.java`
- Create: `aiworker-server/src/main/java/com/aiworker/workflow/runtime/TeamWorkflowAdapter.java`
- Create: `aiworker-server/src/main/java/com/aiworker/workflow/runtime/AgentWorkflowAdapter.java`
- Modify: `aiworker-server/src/main/java/com/aiworker/workflow/runtime/StepAdapterRegistry.java`（仅复用，不改变旧 lookup）
- Test: `aiworker-server/src/test/java/com/aiworker/workflow/runtime/DagNodeAdapterRegistryTest.java`

**Interfaces:**
- Produces: `record DagExecution(WorkflowLease lease, long attemptNo, long reworkNo, String dispatchKey)`。
- Produces: `interface DagNodeAdapter { NodeKind nodeKind(); StepResult execute(WorkflowStep step, WorkflowRunContext context, DagExecution execution); }`。
- Produces: `record TeamNodeResult(String content, Map<String,Object> metadata)`；`interface TeamWorkflowPort { TeamNodeResult run(long teamId, long workspaceId, String prompt, String parentRunId); }`。
- Produces: `DagNodeAdapterRegistry.adapter(NodeKind kind): DagNodeAdapter`；未注册时抛 `IllegalArgumentException("no DAG adapter for " + kind)`。

- [ ] **Step 1：编写失败测试**

```java
package com.aiworker.workflow.runtime;

import com.aiworker.workflow.compiler.ir.*;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class DagNodeAdapterRegistryTest {
    @Test
    void agentAndTeamUseSeparateAdaptersWithoutMutatingContext() {
        StepResult agentResult = StepResult.succeeded("mwf://99/a", "text", "agent-ok", "ok");
        StepResult teamResult = StepResult.succeeded("mwf://99/t", "text", "team-ok", "ok");
        DagNodeAdapterRegistry registry = new DagNodeAdapterRegistry(List.of(
            new AgentWorkflowAdapter((step, ctx) -> agentResult),
            new TeamWorkflowAdapter((teamId, ws, prompt, parent) -> new TeamNodeResult("team-ok", Map.of()))
        ));
        var context = new WorkflowRunContext(1L, 99L, 2L, 3L, Map.of());
        var agent = new WorkflowStep("a", null, null, null, new StepMode.Agent(),
                null, null, null, null, null, null, null, null, NodeKind.AGENT, null);
        var team = new WorkflowStep("t", null, null, null, new StepMode.Team(7L),
                null, null, null, null, null, null, null, null, NodeKind.TEAM, null);
        var execution = new DagExecution(new WorkflowLease(1L, 99L, "owner", 1,
                java.time.Instant.parse("2026-12-02T00:00:30Z")), 1, 0, "k");
        assertSame(agentResult, registry.adapter(NodeKind.AGENT).execute(agent, context, execution));
        assertSame(teamResult, registry.adapter(NodeKind.TEAM).execute(team, context, execution));
        assertTrue(context.outputs().isEmpty());
    }
}
```

- [ ] **Step 2：运行并确认失败**

Run: `mvn -pl aiworker-server -Dtest=DagNodeAdapterRegistryTest test`

Expected: 编译失败，缺少 DAG adapter/registry/port 类型。

- [ ] **Step 3：最小实现**

`DagNodeAdapterRegistry` 构造器接收 `List<DagNodeAdapter>`，按 nodeKind 建不可变 Map，重复 kind 直接抛 `IllegalStateException`。`AgentWorkflowAdapter` 接收函数式端口 `AgentNodeInvoker`（签名 `StepResult execute(WorkflowStep, WorkflowRunContext)`），生产实现把 `StepMode.Agent` 转换为旧 `StepMode.Sequential` 并委托 `StepAdapterRegistry` 的 sequential adapter；prompt/outputVar 仍由旧 adapter 处理。适配器自身不调用 `context.putOutput`，由 Task 12 runner 统一发布。

`TeamWorkflowAdapter` 构造器接收 `TeamWorkflowPort`，实现 `execute` 时用 `pebble` 渲染 prompt，调用 `port.run(teamId, context.workspaceId(), prompt, Long.toString(context.runId()))`，把 content 作为 text output。生产 `TeamWorkflowPort` 使用现有 `TeamTaskService` 创建一个父 runId 为当前 workflow run 的受控 team task，并同步等待任务终态；等待必须有 timeoutSecs（默认 300）和 lease 心跳，超时返回 `StepResult.failed("team node timed out")`。不得调用 `TeamDispatchService` 的无界异步入口充当同步节点；父 attempt 通过 task metadata 记录 `workflowRunId/nodeName/attemptNo/reworkNo/dispatchKey`。teamId 在调用前再次按 workspace 查询，跨租户返回 failed。

- [ ] **Step 4：验证通过**

Run: `mvn -pl aiworker-server -Dtest=DagNodeAdapterRegistryTest,WorkflowRunnerIntegrationTest,WorkflowAclValidatorTest test`

Expected: PASS，退出码 0；旧 adapter registry 行为不变。

- [ ] **Step 5：节点门禁**

通过标准：agent 复用旧调用链；team 同步等待且可超时；适配器不直接修改共享 context；父 attempt 元数据完整；team 跨租户被拒绝；缺 adapter  fail-closed。

---

### Task 10：script、approval、SOP 节点适配器

**Files:**
- Create: `aiworker-server/src/main/java/com/aiworker/workflow/runtime/ScriptWorkflowAdapter.java`
- Create: `aiworker-server/src/main/java/com/aiworker/workflow/runtime/ApprovalWorkflowAdapter.java`
- Create: `aiworker-server/src/main/java/com/aiworker/workflow/runtime/SopWorkflowPort.java`
- Create: `aiworker-server/src/main/java/com/aiworker/workflow/runtime/SopWorkflowAdapter.java`
- Create: `aiworker-server/src/main/java/com/aiworker/workflow/runtime/NodeOutputCodec.java`
- Modify: `aiworker-server/src/main/resources/application.yml`
- Test: `aiworker-server/src/test/java/com/aiworker/workflow/runtime/DagBuiltInAdaptersTest.java`

**Interfaces:**
- Produces: `record NodeOutput(String contentType, Object value, String summary)`。
- Produces: `NodeOutputCodec.from(StepResult result): NodeOutput`；`StepResult toStepResult(NodeOutput output, String payloadUri): StepResult`。
- Produces: `interface SopWorkflowPort { NodeOutput execute(String sopCode, long workspaceId, Map<String,Object> inputs, WorkflowRunContext context); }`。
- Produces: 三个 adapter 的公开构造器：`ScriptWorkflowAdapter(SandboxService sandbox, Path runWorkspaceRoot, SandboxProperties properties)`、`ApprovalWorkflowAdapter(StepAdapterRegistry legacyAdapters)`、`SopWorkflowAdapter(SopWorkflowPort port)`。

- [ ] **Step 1：编写失败测试**

```java
package com.aiworker.workflow.runtime;

import com.aiworker.sandbox.*;
import com.aiworker.workflow.compiler.ir.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class DagBuiltInAdaptersTest {
    @TempDir Path root;

    @Test
    void scriptUsesSandboxAndMapsNonZeroExitToFailure() {
        SandboxService sandbox = request -> new SandboxExecResult(2, "out", "bad", false);
        var properties = new SandboxProperties();
        properties.setEnabled(true);
        var adapter = new ScriptWorkflowAdapter(sandbox, root, properties);
        var step = new WorkflowStep("s", null, null, null, new StepMode.Script("echo ok"),
                null, null, "out", "text", null, null, null, null, NodeKind.SCRIPT, null);
        var context = new WorkflowRunContext(1L, 99L, 2L, 3L, Map.of());
        StepResult result = adapter.execute(step, context, new DagExecution(
                new WorkflowLease(1L, 99L, "o", 1, java.time.Instant.now().plusSeconds(30)), 1, 0, "k"));
        assertEquals(StepResult.State.FAILED, result.state());
        assertTrue(result.errorMessage().contains("exitCode=2"));
    }

    @Test
    void disabledSandboxFailsClosedInsteadOfUsingHostShell() {
        var properties = new SandboxProperties();
        var adapter = new ScriptWorkflowAdapter(request -> { throw new AssertionError("must not execute"); },
                root, properties);
        var step = new WorkflowStep("s", null, null, null, new StepMode.Script("echo ok"),
                null, null, null, null, null, null, null, null, NodeKind.SCRIPT, null);
        assertThrows(IllegalStateException.class, () -> adapter.execute(step,
                new WorkflowRunContext(1L, 99L, 2L, 3L, Map.of()),
                new DagExecution(new WorkflowLease(1L, 99L, "o", 1,
                        java.time.Instant.now().plusSeconds(30)), 1, 0, "k")));
    }
}
```

- [ ] **Step 2：运行并确认失败**

Run: `mvn -pl aiworker-server -Dtest=DagBuiltInAdaptersTest test`

Expected: 编译失败，缺少 script adapter/NodeOutput/NodeOutputCodec；若已有类，则 `disabledSandboxFailsClosed` 失败。

- [ ] **Step 3：最小实现**

`ScriptWorkflowAdapter` 首先检查 `properties.isEnabled()`，false 抛 `IllegalStateException("script node requires sandbox.enabled=true")`，绝不使用 `ProcessBuilder` 或宿主 shell。工作目录为 `runWorkspaceRoot.resolve(String.valueOf(context.workspaceId())).resolve(String.valueOf(context.runId()))`，调用前 `toRealPath` 并验证仍在 run 根内，防路径穿越；只允许当前 run 工作区。构造 `SandboxExecRequest(command, workDir, timeoutSecs>0?timeoutSecs:60, properties.memoryBytes, properties.cpuQuota, properties.pidsLimit)`。exitCode=0 返回 stdout text；非 0 返回 failed，消息含 exitCode；timedOut 返回 failed `"script node timed out"`。stdout/stderr 受 sandbox 既有上限约束，不额外记录敏感环境变量。

`ApprovalWorkflowAdapter` 把 `StepMode.Approval` 映射为旧 `StepMode.AwaitApproval`，构造一个仅 name/mode/必要 timeout 的 `WorkflowStep`，委托旧 `await_approval` adapter；原 pauseToken 原样返回，不生成第二套 token。`SopWorkflowAdapter` 调 port，并以 context 的 workspaceId 和 inputs 为参数；SOP 不存在/跨租户异常转为 failed。`NodeOutputCodec` 只接受 text/json，拒绝二进制和其他 contentType。

`application.yml` 增加：

```yaml
aiworker:
  workflow:
    dag-runtime:
      enabled: ${AIWORKER_DAG_RUNTIME_ENABLED:false}
      lease-seconds: 30
      recovery-batch-size: 50
      team-timeout-seconds: 300
```

- [ ] **Step 4：验证通过**

Run: `mvn -pl aiworker-server -Dtest=DagBuiltInAdaptersTest,DagNodeAdapterRegistryTest,AwaitApprovalRuntimeTest,DockerSandboxServiceTest test`

Expected: PASS，退出码 0；真实 Docker 测试若环境未启用按项目既有假设跳过，但单元测试必须覆盖 disabled fail-closed、非零退出和 timeout。

- [ ] **Step 5：内置节点门禁**

通过标准：script 只走 sandbox；disabled 时拒绝；路径不可逃逸；approval 复用旧 pause；SOP 带 workspace；输出类型仅 text/json；不引入新的外部基础设施。

---

### Task 11：maxAttempts、rejectTo、maxReworks 与两种返工策略

**Files:**
- Create: `aiworker-server/src/main/java/com/aiworker/workflow/runtime/ReworkDecision.java`
- Create: `aiworker-server/src/main/java/com/aiworker/workflow/runtime/ReworkPolicyEngine.java`
- Test: `aiworker-server/src/test/java/com/aiworker/workflow/runtime/ReworkPolicyEngineTest.java`

**Interfaces:**
- Produces: `enum ReworkDecision { NONE, TARGETED_FIX, FULL_REDO }`。
- Produces: `ReworkPolicyEngine.retry(WorkflowStep step, int completedAttempts): boolean`。
- Produces: `ReworkPolicyEngine.rework(WorkflowStep approvalStep, int completedReworks): ReworkDecision`。
- Produces: `ReworkPolicyEngine.affectedNodes(WorkflowGraph graph, String rejectedBy, String rejectTo, ReworkDecision decision): Set<String>`。
- 约定：completedAttempts 是已经完成的执行次数；maxAttempts 默认 1 表示总共最多 1 次，不额外重试。

- [ ] **Step 1：编写失败测试**

```java
package com.aiworker.workflow.runtime;

import com.aiworker.workflow.compiler.WorkflowParser;
import com.aiworker.workflow.compiler.ir.*;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class ReworkPolicyEngineTest {
    private final WorkflowParser parser = new WorkflowParser(new com.fasterxml.jackson.databind.ObjectMapper());

    @Test
    void retriesAndReworksAreBoundedAndFullRedoIncludesRejectTarget() {
        WorkflowStep step = new WorkflowStep("a", null, null, null, new StepMode.Agent(),
                null, null, null, null, null, 2, 1, null, NodeKind.AGENT, ReworkPolicy.FULL_REDO);
        var engine = new ReworkPolicyEngine();
        assertTrue(engine.retry(step, 1));
        assertFalse(engine.retry(step, 2));
        assertEquals(ReworkDecision.FULL_REDO, engine.rework(step, 0));
        assertEquals(ReworkDecision.NONE, engine.rework(step, 1));

        var graph = parser.parse("""
            {"schemaVersion":"2.0","steps":[
              {"name":"fix","mode":{"type":"agent"}},
              {"name":"review","mode":{"type":"approval"},"rejectTo":"fix"}],
             "edges":[{"from":"fix","to":"review","kind":"success"}]}
            """);
        assertEquals(Set.of("fix", "review"), engine.affectedNodes(graph, "review", "fix",
                ReworkDecision.FULL_REDO));
        assertEquals(Set.of("fix"), engine.affectedNodes(graph, "review", "fix",
                ReworkDecision.TARGETED_FIX));
    }
}
```

- [ ] **Step 2：运行并确认失败**

Run: `mvn -pl aiworker-server -Dtest=ReworkPolicyEngineTest test`

Expected: 编译失败，缺少 `ReworkDecision/ReworkPolicyEngine`。

- [ ] **Step 3：最小实现**

```java
public boolean retry(WorkflowStep step, int completedAttempts) {
    int max = step.maxAttempts() == null ? 1 : step.maxAttempts();
    return completedAttempts >= 0 && completedAttempts < max;
}
public ReworkDecision rework(WorkflowStep approvalStep, int completedReworks) {
    int max = approvalStep.maxReworks() == null ? 1 : approvalStep.maxReworks();
    if (completedReworks >= max) return ReworkDecision.NONE;
    return approvalStep.reworkPolicy() == ReworkPolicy.FULL_REDO
            ? ReworkDecision.FULL_REDO : ReworkDecision.TARGETED_FIX;
}
```

`affectedNodes` 对 TARGETED_FIX 只返回 rejectTo；对 FULL_REDO 返回 rejectTo、rejectedBy 及 rejectTo 可达且可达 rejectedBy 的后代集合。任何 rejectTo 不存在或不可达都抛 `IllegalArgumentException`，不能返回部分结果。retry 只适用于 FAILED 且没有成功副作用的节点；pause 的 REJECTED 不消耗 maxAttempts，而消耗 maxReworks。Task 12 在创建新 attempt 前调用本引擎，达到上限后把节点/run 标记 FAILED，事件类型 `retries_exhausted` 或 `reworks_exhausted`。

- [ ] **Step 4：验证通过**

Run: `mvn -pl aiworker-server -Dtest=ReworkPolicyEngineTest,WorkflowDagCompilerTest,WorkflowSchemaValidatorTest test`

Expected: PASS，退出码 0。

- [ ] **Step 5：有界性门禁**

通过标准：maxAttempts=2 最多两次执行；maxReworks=1 最多一次返工；`affectedNodes(TARGETED_FIX)` 策略结果只含 rejectTo，但持久化恢复必须将该节点及其所有后代置为待执行，否则旧成功状态会让调度器跳过返工；full_redo 重置 rejectTo 到 reject 节点的可达子图；所有拒绝/重试都有事件，不产生无界循环。

---

### Task 12：持久化 DAG 执行器、attempt 幂等与崩溃恢复

**Files:**
- Create: `aiworker-server/src/main/java/com/aiworker/workflow/runtime/DagWorkflowRunner.java`
- Create: `aiworker-server/src/main/java/com/aiworker/workflow/runtime/DagRecoveryService.java`
- Modify: `aiworker-server/src/main/java/com/aiworker/workflow/runtime/WorkflowRunner.java`（替换 Task 4 骨架路由）
- Modify: `aiworker-server/src/main/java/com/aiworker/workflow/runtime/WorkflowRunContext.java`（仅新增 lineage 访问器，不改变旧同步语义）
- Modify: `aiworker-server/src/main/java/com/aiworker/workflow/repository/WorkflowDagAttemptMapper.java`
- Test: `aiworker-server/src/test/java/com/aiworker/workflow/runtime/DagWorkflowRunnerIntegrationTest.java`

**Interfaces:**
- Produces: `DagWorkflowRunner(WorkflowRunMapper runs, WorkflowRunStepMapper steps, WorkflowDagAttemptMapper attempts, DagRunSnapshotService snapshots, WorkflowEventService events, WorkflowLeaseService leases, DagScheduler scheduler, DagNodeAdapterRegistry adapters, PayloadStore payloads, ObjectMapper mapper, Clock clock, Duration leaseDuration)`。
- Produces: `WorkflowRunResult run(WorkflowGraph graph, WorkflowRunRequest request)`。
- Produces: `DagRecoveryService(...)` 构造器接收 `DagWorkflowRunner runner, WorkflowRunMapper runs, WorkflowLeaseService leases, Clock clock`；`int recoverExpiredRuns()`。
- Produces: `WorkflowRunResult DagWorkflowRunner.resume(DagRunSnapshot snapshot, WorkflowLease lease, String pauseToken)`。
- Produces: `String dispatchKey(long runId, String nodeName, int attemptNo, int reworkNo)`，格式 `runId:nodeName:attemptNo:reworkNo`，绝不包含 generation。
- Produces: `WorkflowRunContext.conversationId()/parentRunId()/agentId()` 只读访问器。

- [ ] **Step 1：编写失败测试**

```java
package com.aiworker.workflow.runtime;

import com.aiworker.workflow.compiler.WorkflowParser;
import com.aiworker.workflow.compiler.ir.NodeKind;
import com.aiworker.workflow.model.WorkflowRunEntity;
import com.aiworker.workflow.repository.WorkflowRunMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import com.aiworker.aiworkerApplication;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@SpringBootTest(classes = aiworkerApplication.class, webEnvironment = SpringBootTest.WebEnvironment.NONE)
@TestPropertySource(properties = {
    "spring.datasource.url=jdbc:h2:mem:dag_runner_${random.uuid};MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
    "spring.ai.dashscope.api-key=test-key", "spring.main.web-application-type=none",
    "aiworker.workflow.dag-runtime.enabled=true"
})
class DagWorkflowRunnerIntegrationTest {
    @Autowired WorkflowRunner router;
    @Autowired WorkflowParser parser;
    @Autowired WorkflowRunMapper runs;
    @Autowired DagRecoveryService recovery;
    @Autowired JdbcTemplate jdbc;
    @MockitoBean DagNodeAdapterRegistry registry;

    @Test
    void completedAttemptIsNotReplayedAndUnconfirmedAttemptNeedsManualReview() {
        AtomicInteger aCalls = new AtomicInteger();
        AtomicInteger bCalls = new AtomicInteger();
        DagNodeAdapter adapter = new DagNodeAdapter() {
            public NodeKind nodeKind() { return NodeKind.AGENT; }
            public StepResult execute(com.aiworker.workflow.compiler.ir.WorkflowStep step,
                                      WorkflowRunContext context, DagExecution execution) {
                if ("a".equals(step.name())) {
                    aCalls.incrementAndGet();
                    return StepResult.succeeded("mwf://99/a", "text", "a", "ok");
                }
                if (bCalls.incrementAndGet() == 1) throw new AssertionError("simulated crash");
                return StepResult.succeeded("mwf://99/b", "text", "b", "ok");
            }
        };
        when(registry.adapter(NodeKind.AGENT)).thenReturn(adapter);
        var graph = parser.parse("""
            {"schemaVersion":"2.0","steps":[
              {"name":"a","mode":{"type":"agent"},"outputVar":"a"},
              {"name":"b","mode":{"type":"agent"},"outputVar":"b"}],
             "edges":[{"from":"a","to":"b","kind":"success"}]}
            """);
        assertThrows(AssertionError.class, () -> router.run(graph,
                new WorkflowRunRequest(1L, 1L, 99L, "test", Map.of())));
        long runId = jdbc.queryForObject("SELECT MAX(id) FROM aiworker_workflow_run", Long.class);
        jdbc.update("UPDATE aiworker_workflow_run SET lease_expires_at=? WHERE id=?",
                java.sql.Timestamp.from(Instant.now().minusSeconds(1)), runId);
        assertEquals(1, recovery.recoverExpiredRuns());
        assertEquals(1, aCalls.get());
        assertEquals(1, bCalls.get());
        assertEquals("failed", runs.selectById(runId).getState());
        assertTrue(runs.selectById(runId).getErrorMessage().contains("needs_manual_review"));
        assertEquals(2, jdbc.queryForObject(
            "SELECT COUNT(*) FROM aiworker_workflow_dag_attempt WHERE run_id=?", Integer.class, runId));
    }
}
```

- [ ] **Step 2：运行并确认失败**

Run: `mvn -pl aiworker-server -Dtest=DagWorkflowRunnerIntegrationTest test`

Expected: 编译失败，缺少 `DagWorkflowRunner/DagRecoveryService`；实现后测试必须真正调用 recovery，不得用空断言代替。

- [ ] **Step 3：最小实现**

`run` 流程：

1. 创建 run 行：runtimeVersion=`dag-v2`，state=running，lease_generation=0；保存 initialInputRef 和 snapshotRef；写 `run_started` 事件。
2. acquire lease；启动虚拟线程心跳（lease/3）。heartbeat 捕获 LeaseLostException 并中断执行线程。
3. 从 snapshot 重建 graph 和 context；读取 attempt/step 状态。每个 ready 节点按原索引提交到有界虚拟线程池；每线程执行前 `leases.requireCurrent`。
4. 用 dispatchKey 插入 attempt，state=dispatched；唯一键冲突则读取已有 attempt：已 completed 则复用结果，不再次调用 adapter；dispatched 且 generation 已过期则接管，generation 不同不能覆盖新 owner。
5. 调 adapter；把结果写 step（attemptNo/reworkNo/generation）、payload、context outputs，再在同一数据库事务内把 attempt 标 completed 并 append `node_succeeded/skipped/failed` 事件。所有 UPDATE 带 runId+workspaceId+generation；影响行不是 1 抛 LeaseLostException。
6. retry 在完成失败 attempt 后由 `ReworkPolicyEngine.retry` 决定，attemptNo+1，dispatchKey 不含 generation；pause 返回 paused，释放 lease 并保留 attempt。
7. ready 为空时重新 decide；全部终态写 succeeded/failed、`run_completed` 事件和现有 `WorkflowCompletionEvent`（保持 dedup key `wf-run-{runId}`）。最终输出按 stepIndex 最后一个非空 outputRef，兼容旧语义。
8. `finally` 取消心跳并 release lease；LeaseLostException 只记录 `lease_lost`，不得写 failed 覆盖新 owner。

并行写共享 context 时必须使用 `WorkflowRunContext.branchSnapshot()`；各分支输出按 stepIndex 升序合并，后索引覆盖同名变量，保持 later-index-wins。join 只在调度器放行后读取合并结果。外部调用在事务外，写库事务尽量小；不能持 run 行锁调用 agent/team/script。

`DagRecoveryService.recoverExpiredRuns` 按 workspace+run 查询 state=running/paused 且 lease 过期的行，批量默认 50；对每行先 acquire 新 generation，再加载快照、恢复 context（按 stepIndex/iterationIndex 重放 succeeded step 的 outputRef）、把旧 dispatched attempt 标 `needs_manual_review` 并将 run 置为 failed，除非适配器未来能提供可验证的幂等接管契约；当前不得盲目重放。没有任何 attempt 的节点重新 ready；已 completed 的节点直接复用。恢复不得依赖 JVM 内存，不得重新执行已成功节点；外部副作用无法确认时标 `needs_manual_review` 并失败，不盲目重放。测试使用固定 Clock 和可注入 adapter，不靠 sleep。

- [ ] **Step 4：验证通过**

Run: `mvn -pl aiworker-server -Dtest=DagWorkflowRunnerIntegrationTest,DagEdgeRoutingTest,WorkflowEventServiceTest,WorkflowLeaseServiceTest,WorkflowRunnerIntegrationTest,AwaitApprovalRuntimeTest test`

Expected: PASS，真实退出码 0。

- [ ] **Step 5：崩溃与并发门禁**

通过标准：崩溃后能恢复；已成功 attempt 不重放；未完成且无法确认副作用的 attempt 转 `needs_manual_review`，不自动重放；旧执行者写 step/event/run 全部被 fencing 拒绝；并行输出确定；completion 事件不重复；失败不会在 lease 丢失后被旧 owner 覆盖。

---

### Task 13：DAG pause/resume、审批拒绝返工与旧恢复兼容

**Files:**
- Create: `aiworker-server/src/main/java/com/aiworker/workflow/runtime/DagWorkflowResumer.java`
- Modify: `aiworker-server/src/main/java/com/aiworker/workflow/runtime/WorkflowResumer.java`
- Modify: `aiworker-server/src/main/java/com/aiworker/workflow/runtime/ApprovalResumeBridge.java`
- Modify: `aiworker-server/src/main/java/com/aiworker/workflow/repository/WorkflowRunPauseMapper.java`
- Test: `aiworker-server/src/test/java/com/aiworker/workflow/runtime/DagWorkflowResumeIntegrationTest.java`
- Test: `aiworker-server/src/test/java/com/aiworker/workflow/WorkflowResumeControllerTest.java`

**Interfaces:**
- Produces: `DagWorkflowResumer.resume(String pauseToken, ResumeOutcome outcome, byte[] resumePayloadBody): WorkflowRunResult`。
- Produces: `WorkflowRunPauseMapper.selectOpenByTokenForUpdate(String pauseToken): WorkflowRunPauseEntity`。
- Produces: `WorkflowRunPauseEntity` 新字段 `Integer attemptNo, Integer reworkNo`，V203 中允许 NULL，仅 v2 写入。
- Consumes: Task 12 的 snapshot/lease/recovery 和 Task 11 的 rework engine。

- [ ] **Step 1：编写失败测试**

```java
package com.aiworker.workflow.runtime;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import com.aiworker.aiworkerApplication;
import com.aiworker.workflow.model.*;
import com.aiworker.workflow.repository.*;
import java.time.LocalDateTime;
import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(classes = aiworkerApplication.class, webEnvironment = SpringBootTest.WebEnvironment.NONE)
@TestPropertySource(properties = {
    "spring.datasource.url=jdbc:h2:mem:dag_resume_${random.uuid};MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
    "spring.ai.dashscope.api-key=test-key", "spring.main.web-application-type=none"
})
class DagWorkflowResumeIntegrationTest {
    @Autowired WorkflowResumer legacyResumer;
    @Autowired WorkflowRunMapper runs;
    @Autowired WorkflowRunStepMapper steps;
    @Autowired WorkflowRunPauseMapper pauses;
    @Autowired JdbcTemplate jdbc;

    @Test
    void foreignPauseTokenCannotResumeDagRun() {
        WorkflowRunEntity run = new WorkflowRunEntity();
        run.setWorkflowId(1L); run.setRevisionId(1L); run.setWorkspaceId(99L);
        run.setState("paused"); run.setRuntimeVersion("dag-v2"); run.setTriggeredBy("test"); runs.insert(run);
        WorkflowRunEntity foreign = new WorkflowRunEntity();
        foreign.setWorkflowId(2L); foreign.setRevisionId(1L); foreign.setWorkspaceId(100L);
        foreign.setState("paused"); foreign.setRuntimeVersion("dag-v2"); foreign.setTriggeredBy("test"); runs.insert(foreign);
        WorkflowRunPauseEntity pause = new WorkflowRunPauseEntity();
        pause.setRunId(foreign.getId()); pause.setStepId(1L); pause.setPauseKind("approval");
        pause.setPauseToken("foreign-token"); pause.setPausedAt(LocalDateTime.now()); pauses.insert(pause);
        assertThrows(RuntimeException.class, () -> legacyResumer.resume(
                new com.aiworker.workflow.compiler.WorkflowParser(new com.fasterxml.jackson.databind.ObjectMapper())
                        .parse("{\"schemaVersion\":\"1.0\",\"steps\":[]}"),
                "foreign-token", ResumeOutcome.APPROVED, null));
        assertEquals("paused", runs.selectById(run.getId()).getState());
        assertEquals("paused", runs.selectById(foreign.getId()).getState());
    }
}
```

- [ ] **Step 2：运行并确认失败**

Run: `mvn -pl aiworker-server -Dtest=DagWorkflowResumeIntegrationTest,WorkflowResumeControllerTest test`

Expected: 编译失败，缺少 `DagWorkflowResumer` 或新 pause 字段/mapper 方法。

- [ ] **Step 3：最小实现**

`WorkflowResumer.resume` 在载入 pause/run 后增加分支：runtimeVersion 为 `dag-v2` 时调用 `DagWorkflowResumer.resume(pauseToken,outcome,body)` 并立即返回；不得使用 graph 参数重新线性推进。旧 run 保持原 `continueFromIndex` 代码不变。

`DagWorkflowResumer` 在事务内按 token+runId+workspace 锁定 pause，检查 resumedAt；重复返回既有结果/ALREADY_RESOLVED，不再次执行。APPROVED：记录 resumePayloadRef，把暂停 attempt 标 succeeded，释放 pause 所属旧租约，重新 acquire generation，加载 run 的快照而不是最新 revision，恢复 context 后从 ready 节点继续。REJECTED：不标 succeeded；调用 rework engine，completedReworks+1；TARGETED_FIX 重置 rejectTo 节点，FULL_REDO 重置 affectedNodes 子图，旧 attempt 保留为历史并创建 reworkNo+1 的新 attempt；达到上限则 run=failed。TIMEOUT/CANCELLED：run=failed 并写终态事件，不重试。

`ApprovalResumeBridge` 仍按 externalApprovalId 找 open pause、仍用锁定 revision 做 ACL 校验，但 v2 控制流从 snapshot 加载；ACL 不通过则不恢复。`WorkflowResumeController` 继续在调用前校验 run workspace、pauseToken/run 耦合；跨租户或 foreign token 返回 404，测试不得放宽。V203 为 pause 表增加 attempt_no/rework_no 和 `(run_id, step_id, attempt_no, rework_no)` 唯一索引；旧 pause 行 NULL 不受影响。

- [ ] **Step 4：验证通过**

Run: `mvn -pl aiworker-server -Dtest=DagWorkflowResumeIntegrationTest,WorkflowResumeControllerTest,AwaitApprovalRuntimeTest,WorkflowApprovalResumeBridgeTest,ApprovalWorkflowServiceRecoveryTest test`

Expected: PASS，退出码 0。

- [ ] **Step 5：暂停恢复门禁**

通过标准：APPROVED 恰好继续一次；重复 resume 幂等；REJECTED 按策略返工且不超 maxReworks；TIMEOUT/CANCELLED 终止；旧 v1 resume 不改变；foreign token/跨租户 404；恢复使用运行快照而非最新 revision。

---

### Task 14：trigger 去重、v2 路由与 Phase 1 总验收

**Files:**
- Create: `aiworker-server/src/main/resources/db/migration/h2/V209__trigger_dispatch_dedup.sql`
- Create: `aiworker-server/src/main/resources/db/migration/mysql/V209__trigger_dispatch_dedup.sql`
- Create: `aiworker-server/src/main/resources/db/migration/kingbase/V209__trigger_dispatch_dedup.sql`
- Create: `aiworker-server/src/main/java/com/aiworker/trigger/model/WorkflowTriggerDispatchEntity.java`
- Create: `aiworker-server/src/main/java/com/aiworker/trigger/repository/WorkflowTriggerDispatchMapper.java`
- Create: `aiworker-server/src/main/java/com/aiworker/trigger/ingest/TriggerDispatchDedupService.java`
- Modify: `aiworker-server/src/main/java/com/aiworker/trigger/ingest/TriggerEventIngestService.java`
- Modify: `aiworker-server/src/main/java/com/aiworker/trigger/dispatch/TriggerDispatcher.java`
- Modify: `aiworker-server/src/main/resources/application.yml`
- Test: `aiworker-server/src/test/java/com/aiworker/trigger/TriggerDispatchDedupServiceTest.java`
- Test: `aiworker-server/src/test/java/com/aiworker/trigger/TriggerDispatcherWorkflowTest.java`
- Test: `aiworker-server/src/test/java/com/aiworker/workflow/WorkflowPhase1AcceptanceTest.java`

**Interfaces:**
- Produces: `enum DispatchClaim { NEW, DUPLICATE }`；`TriggerDispatchDedupService.claim(String eventId, long workspaceId, long triggerId): DispatchClaim`。
- Produces: `TriggerDispatchDedupService.complete(String eventId, long workspaceId): void`；`release(String eventId, long workspaceId): void`。
- Produces: `WorkflowTriggerDispatchEntity` 字段 `Long id, String eventId, long workspaceId, long triggerId, String state, Instant createdAt, Instant completedAt`；state 为 `reserved/succeeded`。
- Produces: `TriggerDispatcher.dispatch(...)` 保持原签名，通过 `WorkflowRunner` 自动路由 v1/v2。

- [ ] **Step 1：编写失败测试**

```java
package com.aiworker.trigger;

import com.aiworker.trigger.ingest.TriggerDispatchDedupService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import com.aiworker.aiworkerApplication;
import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(classes = aiworkerApplication.class, webEnvironment = SpringBootTest.WebEnvironment.NONE)
@TestPropertySource(properties = {
    "spring.datasource.url=jdbc:h2:mem:trigger_dedup_${random.uuid};MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
    "spring.ai.dashscope.api-key=test-key", "spring.main.web-application-type=none"
})
class TriggerDispatchDedupServiceTest {
    @Autowired TriggerDispatchDedupService service;
    @Autowired JdbcTemplate jdbc;

    @Test
    void duplicateClaimIsIdempotentAndReleaseAllowsRetry() {
        assertEquals(TriggerDispatchDedupService.DispatchClaim.NEW, service.claim("e1", 99L, 7L));
        assertEquals(TriggerDispatchDedupService.DispatchClaim.DUPLICATE, service.claim("e1", 99L, 7L));
        service.release("e1", 99L);
        assertEquals(TriggerDispatchDedupService.DispatchClaim.NEW, service.claim("e1", 99L, 7L));
        service.complete("e1", 99L);
        assertEquals(TriggerDispatchDedupService.DispatchClaim.DUPLICATE, service.claim("e1", 99L, 7L));
        assertThrows(RuntimeException.class, () -> service.claim("e1", 100L, 7L));
    }
}
```

- [ ] **Step 2：运行并确认失败**

Run: `mvn -pl aiworker-server -Dtest=TriggerDispatchDedupServiceTest,TriggerDispatcherWorkflowTest test`

Expected: 编译失败，缺少去重 service/entity/mapper；若类存在则 claim 断言失败。

- [ ] **Step 3：最小实现**

V209 三份 SQL 创建 `aiworker_workflow_trigger_dispatch`：`id`、`event_id VARCHAR(255)`、`workspace_id BIGINT`、`trigger_id BIGINT`、`state VARCHAR(16)`、`created_at`、`completed_at`，唯一键 `event_id`（事件 ID 全局唯一，跨 workspace 复用必须失败），普通索引 `(workspace_id,trigger_id,state)`。MySQL 使用 InnoDB/自增，Kingbase/H2 使用各自 identity；不删除已有 trigger_event 去重记录。

`TriggerDispatchDedupService.claim` 用单条 INSERT 抢占，唯一键冲突时只按 eventId 查询已存在的全局记录：workspaceId 与 triggerId 均相同才返回 DUPLICATE；任一不同都抛 `IllegalStateException("trigger event reused across workspace or trigger")`，不得返回 DUPLICATE。`complete` 只把同 workspace 的 reserved 更新为 succeeded；`release` 只把同 workspace 的 reserved 更新为 released 保留 owner，原 owner 可重新 claim，其他 workspace/trigger 仍不得抢占，succeeded 不可回退。`complete`/`release` 不得影响其他 workspace 的记录。

`TriggerEventIngestService` 顺序改为：解析事件 → 原限流 → `claim` → 记录 trigger_event → dispatch。dispatch 成功后 complete；dispatch 抛异常时 release 并保留原失败审计，允许同一 eventId 下次重试。DUPLICATE 直接返回 `Reason.DUPLICATE`，不重复插 trigger_event、不创建第二个 run。同步/异步两条路径使用同一 service。不得在 dispatch 前永久消耗去重键。

`TriggerDispatcher` 不自行判断 schema；继续 workspace-scoped graphLoader 和原渲染逻辑，调用 `WorkflowRunner.run`，由 Task 4 路由。v2 关闭开关时 dispatch 返回明确失败并释放去重键，不退化成 v1。

- [ ] **Step 4：验证通过**

Run: `mvn -pl aiworker-server -Dtest=TriggerDispatchDedupServiceTest,TriggerDispatcherWorkflowTest,TriggerEventIngestServiceTest,WorkflowCompletionTriggerTest test`

Expected: PASS，真实退出码 0。

- [ ] **Step 5：Phase 1 总验收测试**

`WorkflowPhase1AcceptanceTest` 必须包含以下实际测试，不允许只断言 bean 存在：

```java
@Test
void phaseOneAcceptsDeterministicJoinRecoveryAndBoundedRework() {
    // 构造 root→left/right→join→approval 的 v2 图，approval.rejectTo=left，
    // maxAttempts=2、maxReworks=1、reworkPolicy=targeted_fix。
    // 1. left/right 用 CountDownLatch 控制 right 先完成；join 输出按原 stepIndex 合并。
    // 2. approval 返回 paused；APPROVED 恢复后 run=succeeded，join 只执行一次。
    // 3. 另一 run 的 approval REJECTED 后 left 的 reworkNo=1，approval 再次拒绝时 run=failed。
    // 4. 第三步通过 recovery 服务过期租约后执行；旧 generation 写 step 返回 0。
    // 5. 事件按 eventSeq 连续，completed attempt 总数与事件 node_* 数量一致。
}
```

通过标准（全部必须满足）：

- 显式 DAG、并行 ready、all-success join、条件边、failure 路径均有集成测试。
- `agent/team/script/approval/sop` 五类节点至少一个真实适配器集成测试；team/script 外部依赖用确定性 stub，sandbox disabled 有真实 fail-closed 测试。
- `rejectTo/maxAttempts/maxReworks/targeted_fix/full_redo` 有边界测试，重试/返工不越界。
- 崩溃恢复后已完成节点不重复；旧 generation 不能覆盖 run/step/event/pause/attempt。
- 快照在 revision 变更后仍可恢复；跨 workspace snapshot/resume/trigger 全部拒绝。
- pause 重复恢复幂等；v1 线性、fan_out、暂停恢复、API 404 语义回归通过。
- trigger 同 eventId 只创建一个 run；dispatch 失败释放 key 后可重试。
- 全量退出码为 0；Maven 串行执行，未修改生产代码之外的基础设施，未提交。

Run: `mvn -pl aiworker-server -Dtest=WorkflowPhase1AcceptanceTest,WorkflowRunnerIntegrationTest,AwaitApprovalRuntimeTest,WorkflowResumeControllerTest,TriggerDispatcherWorkflowTest,TriggerEventIngestServiceTest,WorkflowCompletionTriggerTest test`

随后运行全量回归：`mvn -pl aiworker-server test`，记录真实退出码。若全量失败，修复后重新运行同一完整命令，不使用 `-DskipTests` 或 `-q` 伪装通过。

---

## 自检清单（写计划时已执行）

### Spec 覆盖

| 设计 Phase 1 要求 | 对应任务 |
|---|---|
| 节点状态机与依赖调度 | Task 1、2、7、12 |
| 并行分支、汇合 | Task 7、8、12 |
| 条件边、失败路径 | Task 2、8 |
| agent/team/script/approval/sop | Task 9、10、12、13 |
| rejectTo/maxAttempts/maxReworks | Task 2、11、12、13 |
| targeted_fix/full_redo | Task 11、13 |
| 不可变运行快照 | Task 4、12、13 |
| 权威事件日志 | Task 5、12、14 |
| workflow lease/generation fencing | Task 6、12、13 |
| 崩溃恢复 | Task 12、13、14 |
| 崩溃后可恢复、旧执行者不能覆盖、并行确定、重试返工有界 | Task 12、14 验收 |

### 类型一致性

- `DagNodeStatus`、`DagDecision`、`DagExecution`、`WorkflowLease`、`WorkflowEvent`、`DagRunSnapshot`、`ReworkDecision` 在后续任务中保持同名同字段。
- `WorkflowGraph` 的四参数 record 与旧三参数构造器并存；`WorkflowStep` 新字段固定在末尾，所有构造器显式委托。
- `StepMode` 新增分支与 `NodeKind` 一一对应；parser、validator、ACL、adapter registry 使用相同的小写 typeName 和大写枚举名。
- 新增 lease/event/attempt 时间统一 `Instant`；pause 表现有时间统一 `LocalDateTime`。Task 6 的 mapper 参数、Task 12 的 Clock 和测试 Timestamp 与对应实体保持一致。
- `dispatchKey` 只含 runId/nodeName/attemptNo/reworkNo；generation 仅用于 fencing，不进入幂等键。
- 所有数据库读写方法均含 runId/workspaceId，恢复/暂停方法额外校验 revision/runtimeVersion。

### 暂停恢复与跨租户风险

- v2 resume 必须使用 snapshot，禁止用调用方传入 graph 覆盖运行定义。
- pause 行锁、token/run 耦合、workspace 校验和 resumedAt 幂等同时生效；旧 v1 分支不变。
- REJECTED 与 FAILED 区分：拒绝进入 rework，失败进入 attempt retry；两者都有上限和事件。
- lease 丢失后的旧线程只能中断/退出，不能写 failed、completed 或 completion 事件。
- snapshot、payload、event、attempt、pause、team/SOP、trigger 查询全部带 workspaceId；foreign token 和跨租户 ID 对外仍返回 404。
- 外部 eventId 全局唯一，跨 workspace/trigger 复用直接拒绝；无 eventId 的 payload 回退键带 workspaceId + triggerId，避免跨租户误拦。dispatch 失败把 reserved 转为 released（保留 owner，仅原 owner 可重试），成功后永久 succeeded，避免“失败吞事件”和“成功重复 run”。

### 占位符与提交指令检查

- 本计划没有 TBD、TODO、“稍后实现”或“类似 Task N”；每个任务都有真实失败测试代码、命令、预期失败原因、最小实现和通过标准。
- 本计划没有 commit 步骤；Global Constraints 明确禁止提交。
- Task 8 的验证命令使用真实类名 `WorkflowDagCompilerTest`；执行者不得引用不存在的测试类。
- Task 12 的崩溃测试必须使用 adapter 故障点和真实 recovery 调用，不得以 bean 非空或空断言代替。
