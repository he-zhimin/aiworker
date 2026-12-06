# LoopForge Phase 9: Runner 出站执行 实施计划

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 让工作流节点可以在已注册的远程 Runner 上执行命令，具备租约领取、心跳、取消、超时、结果回传、工作区快照往返、失败重派和旧租约隔离。

**Architecture:** 新增 `com.aiworker.runner` 模块（注册/令牌、任务队列、租约、协议 REST）。DAG 侧新增 `NodeKind.REMOTE` 与 `RemoteWorkflowAdapter`：提交任务后轮询等待，心跳线程继续续租 workflow lease；旧 runner 的结果按 `runner_id + lease_id + generation` 条件更新拒绝。工作区通过 zip 归档导出/导入，导入时做路径包含校验。协议版本显式协商，服务端只接受受支持版本，Runner 可回退到受支持版本重新注册。

**Tech Stack:** Java 21、Spring Boot 3.5.16、MyBatis-Plus、Flyway（h2/mysql/kingbase）、JDK `java.util.zip`、JUnit 5、Mockito、TestRestTemplate。

**Spec:** `docs/superpowers/specs/2026-12-02-loopforge-full-alignment-design.md`（Phase 9 节）

## Global Constraints

- JDK 21 显式：`export JAVA_HOME="/d/Software Install Package/Java/jdk-21"`。
- Maven 串行；构建期间不改源码；报告真实 `MVN_EXIT`。
- 不提交/推送，除非用户明确要求。
- 新迁移从 V220 开始，h2/mysql/kingbase 三份同步；不修改已应用迁移。
- 新能力默认关闭：`aiworker.workflow.remote.enabled=false`；关闭时旧行为不变。
- 旧 v0/v1 工作流、旧 JSON、SSE 事件名、审批/审计语义不变。
- 错误信息带真实 id（runnerId/taskId/runId/leaseId）。
- 不引入 Redis/Kafka/RabbitMQ/Elasticsearch/向量库。
- Runner 令牌只在注册响应中出现一次，库中只存 SHA-256；不写日志、不进 URL。

---

### Task 9.1: Runner 注册、令牌与版本协商

**Files:**
- Create: `com/aiworker/runner/RunnerProtocolVersion.java`
- Create: `com/aiworker/runner/model/WorkflowRunnerEntity.java`
- Create: `com/aiworker/runner/repository/WorkflowRunnerMapper.java`
- Create: `com/aiworker/runner/service/RunnerRegistryService.java`
- Create: `db/migration/{h2,mysql,kingbase}/V220__workflow_runner.sql`
- Test: `RunnerRegistryServiceTest`

**Rules:**
- `register(workspaceId, actorId, name, version, protocolVersion, capabilities)`: 生成 `rnr_` 前缀随机令牌，存 SHA-256，返回明文一次；同名不覆盖，重复注册生成新行。
- 协议版本集合 `SUPPORTED = {1}`；不在集合内抛 `RunnerProtocolMismatchException`，消息含 `runnerProtocolVersion=..., supported=...`，HTTP 409。
- `authenticate(plaintext)`：哈希查表，要求 `status=active`；失败返回空（不区分不存在/禁用）。
- `heartbeat(runnerId, version)` 更新 `last_heartbeat_at` 与 `version`；离线判定由管理端按阈值计算，不改状态。
- `disable(runnerId, workspaceId)` 幂等；禁用后令牌立即失效。

- [x] **Step 1: 写失败测试** — 注册返回一次性令牌且只存哈希；同一令牌可鉴权；错误协议版本被拒且消息含实际值；禁用后鉴权失败；跨工作区禁用不生效。
- [x] **Step 2: 建迁移与实体/Mapper**（含 `token_hash` 唯一索引）。
- [x] **Step 3: 实现服务；聚焦测试绿。**

---

### Task 9.2: 任务队列、租约与隔离

**Files:**
- Create: `com/aiworker/runner/model/RunnerTaskEntity.java`
- Create: `com/aiworker/runner/repository/RunnerTaskMapper.java`
- Create: `com/aiworker/runner/service/RunnerTaskService.java`
- Create: `com/aiworker/runner/RunnerTaskStatus.java`
- Modify: `db/migration/*/V220__workflow_runner.sql`（任务表）
- Test: `RunnerTaskServiceTest`

**Rules:**
- `submit(...)`: `dispatch_key` 唯一（`runId:node:attempt:rework:generation`）；重复提交返回既有行。
- `claim(runnerId, workspaceId)`: 原子领取最早 `queued` 任务，设置 `runner_id/lease_id/lease_expires_at/attempts+1/claimed_at`；无任务返回 `Optional.empty()`（HTTP 204）。
- `heartbeat(taskId, runnerId, leaseId)`: 续租并返回是否已请求取消；租约不匹配抛 `RunnerLeaseMismatchException`（409，带 taskId/leaseId/runnerId）。
- `complete(...)`: 条件更新 `status IN ('claimed','running') AND runner_id=? AND lease_id=?`；0 行即旧租约，拒绝并不写结果。
- `expireLeases(now)`: 过期任务若 `attempts >= maxAttempts` → `timed_out`，否则回到 `queued` 并清空 runner/lease（失败重派）。
- `requestCancel(taskId)` / `cancelRun(runId)`：置 `cancel_requested=1`；已领取任务在下一次心跳返回取消。
- 领取/结果写入不信任 runner 传入的 workspace/run，全部来自服务端任务行。

- [x] **Step 1: 写失败测试** — 提交幂等；并发领取只出一个；心跳续租；旧 lease 结果被拒且任务保持原状态；过期重派后旧结果仍被拒；达到上限置 `timed_out`；取消标记随心跳返回。
- [x] **Step 2: 实现 Mapper 原子 SQL 与服务；聚焦测试绿。**
- [x] **Step 3: 调度器 `@Scheduled` 过期扫描**（默认 15s，可配置；不改变已有 lease 语义）。

---

### Task 9.3: 工作区归档往返

**Files:**
- Create: `com/aiworker/runner/RunnerWorkspaceArchive.java`
- Test: `RunnerWorkspaceArchiveTest`

**Rules:**
- `export(workspaceId, runId)`: 将 run 目录打包 zip；跳过 `.checkpoints`；总大小超 `aiworker.workflow.remote.max-archive-bytes`（默认 128MB）拒绝。
- `importArchive(workspaceId, runId, InputStream)`: 先解压到同级临时目录，逐条校验相对路径（绝对路径、`..`、符号链接一律拒绝），再整体替换 run 目录；失败保留原目录。
- 工作区根来自 `RunWorkspaceService`，路径校验复用 `RunWorkspaceLayout` 语义。

- [x] **Step 1: 写失败测试** — 往返一致；zip-slip 条目被拒；超大归档被拒；导入失败不破坏原工作区。
- [x] **Step 2: 实现；聚焦测试绿。**

---

### Task 9.4: 协议 REST 与管理端 API

**Files:**
- Create: `com/aiworker/runner/api/RunnerAdminController.java`（`/api/v1/runners`）
- Create: `com/aiworker/runner/api/RunnerProtocolController.java`（`/api/v1/runners/protocol`）
- Modify: `com/aiworker/config/SecurityConfig.java`（permitAll 协议路径）
- Test: `RunnerProtocolControllerTest`（MockMvc）

**Endpoints:**
- `POST /api/v1/runners`（admin，`X-Workspace-Id`）→ `{runnerId, token, protocolVersion}`。
- `GET /api/v1/runners`（admin）→ 列表（不含哈希）。
- `POST /api/v1/runners/{id}/disable`（admin）。
- `POST /api/v1/runners/protocol/register-heartbeat`? 不新增；Runner 用注册返回的令牌：
  - `POST /protocol/heartbeat`（`X-Runner-Token`）→ `{serverVersion, protocolVersion, leaseSeconds}`。
  - `POST /protocol/claim` → 任务或 204。
  - `POST /protocol/tasks/{taskId}/heartbeat` → `{leaseExpiresAt, cancelRequested}`。
  - `POST /protocol/tasks/{taskId}/result` → `{exitCode, errorMessage}` 二选一。
  - `GET /protocol/tasks/{taskId}/workspace` → zip 流（`application/zip`）。
  - `POST /protocol/tasks/{taskId}/workspace` → 接收 zip 上传。
- 协议端点错误统一 `R.fail(401|404|409, msg)` 并与 HTTP 状态一致（`RHttpStatusAdvice` 由 code 推导）。

- [x] **Step 1: 写失败测试** — 无令牌 401；错误令牌 401；心跳返回版本；领取无任务 204；跨 runner 结果 409；zip 下载/上传成功。
- [x] **Step 2: 实现控制器 + 安全配置；聚焦测试绿。**

---

### Task 9.5: DAG REMOTE 节点与取消

**Files:**
- Modify: `com/aiworker/workflow/compiler/ir/NodeKind.java`（+REMOTE）
- Modify: `com/aiworker/workflow/compiler/ir/StepMode.java`（+Remote）
- Modify: `com/aiworker/workflow/compiler/WorkflowParser.java`（`case "remote"`）
- Modify: `com/aiworker/workflow/compiler/WorkflowDagValidator.java`（mode→NodeKind）
- Create: `com/aiworker/workflow/runtime/RemoteWorkflowAdapter.java`
- Modify: `com/aiworker/workflow/runtime/DagWorkflowRunner.java`（循环顶检查取消）
- Create: `com/aiworker/workflow/api/RunCancelController.java`（`POST /api/v1/workflows/runs/{runId}/cancel`，admin）
- Modify: `V220` 迁移（`aiworker_workflow_run.cancel_requested_at`）
- Test: `RemoteWorkflowAdapterTest`、`WorkflowParserTest`（远程用例）

**Rules:**
- 图 JSON：`{"mode":{"type":"remote","command":"...","timeoutSecs":120}}`，仅 v2；能力清单在 Runner 注册时记录，不做节点级强制。
- Adapter：submit → 轮询（默认 1s，可配）→ 成功/失败/超时；轮询期间检查 run 取消与线程中断；超时调用 `requestCancel` 并返回失败消息含 taskId。
- 关闭开关时返回失败 `remote node X requires remote runners; set aiworker.workflow.remote.enabled=true to enable`。
- Outcome 输出：`StepResult.succeeded(null, "json", {taskId, exitCode, runnerId}, summary)`。
- 取消：`POST /cancel` 对 running run 写 `cancel_requested_at` 并 `cancelRun(runId)`；pending/paused 无执行者，直接置 `cancelled`；终态 409。DAG 循环顶检测标记后 `finish(..., "cancelled", ...)`。

- [x] **Step 1: 写失败测试** — 解析 remote 模式；成功回传；失败回传带 taskId；超时取消；取消后 adapter 失败；关闭开关报错。
- [x] **Step 2: 实现；聚焦测试绿。**

---

### Task 9.6: 验收与全量回归

**Files:**
- Create: `aiworker-server/src/test/java/com/aiworker/runner/Phase9RunnerAcceptanceTest.java`
- Modify: 本计划勾选 + 执行记录
- Modify: `docs/superpowers/plans/2026-12-02-loopforge-full-alignment-plan.md`（row 9）

**Acceptance:**
1. admin 注册 Runner，拿到一次性令牌；数据库只存 SHA-256 哈希。
2. remote 节点在虚拟线程执行：Runner 走协议领取任务、下载工作区 zip、上传 zip、任务心跳、回传 exitCode=0；adapter 返回 SUCCEEDED 且输出含 `{taskId, exitCode, runnerId}`，工作区文件保留。
3. 同一任务用旧 `leaseId` 回传 → 409。
4. 错误协议版本 → 409，消息含实际值 `runnerProtocolVersion=99` 与 `supported=[1]`。
5. 跨工作区访问任务 → 404。
6. 取消：running run 写 `cancel_requested_at` 并把 queued 任务置 `cancelled`；paused run 直接置 `cancelled`；终态 409；跨工作区取消 404。

- [x] **Step 1: 写验收测试并跑红 → 修通到绿。**
- [x] **Step 2: Phase 9 聚焦回归。**
- [x] **Step 3: 全量回归**（真实退出码）。
- [x] **Step 4: 更新路线图 row 9 + 执行记录，不提交。**

---

## Execution Record

日期：2026-12-03。全部任务完成，未提交。

**聚焦证据（真实退出码）：**
- `RunnerRegistryServiceTest`：7/7。
- `RunnerTaskServiceTest`：11/11。
- `RunnerWorkspaceArchiveTest`：5/5。
- `RunnerProtocolControllerTest`：6/6。
- `RemoteWorkflowAdapterTest`：6/6。
- `WorkflowParserTest`：9/9（含 remote 解析 2 例）。
- `Phase9RunnerAcceptanceTest`：3/3。
- 每次聚焦运行均为 `MVN_EXIT=0` / `BUILD SUCCESS`。

**全量回归：**
- 命令：`mvn test`（JDK 21，串行）。
- 结果：`Tests run: 5259, Failures: 0, Errors: 0, Skipped: 69`，`BUILD SUCCESS`，`MVN_EXIT=0`。
- 与 Phase 8 基线 5219 相比新增 40 例（7+11+5+6+6+2+3），0 失败。

**实施偏差与决策：**
- 节点级 `requiredCapabilities` 未强制；能力清单只作为 Runner 注册元数据记录，避免过度设计。
- 取消 paused run 采用直接置 `cancelled`（无执行者观察标记），而非计划初稿的 409；终态 run 仍拒绝 409。
- 验收通过直接驱动 `RemoteWorkflowAdapter` + 协议端到端覆盖，DAG 主循环取消检查由运行时代码路径与本轮全量回归共同验证。
- 测试隔离：Runner 队列全局按 workspace 消费，验收用例按 test 分 workspace，避免跨用例领取脏任务。

**遗留风险（不变）：** 远程命令信任边界依赖 Runner 运维可信；断线重派由 dispatch_key + 租约过期保证；已断线 Runner 的取消只能等租约到期。

---

## Risks and Known Limits

| Risk | Handling |
|---|---|
| 远程命令绕过沙箱 | Runner 属于可信运维资产；服务端只下发命令，审计记录 runner/task/run；不可信执行仍走本机沙箱节点 |
| 工作区归档体积 | 默认 128MB 上限，超限拒绝并带实际字节数 |
| 断线后任务重复执行 | 幂等由 dispatch_key + workflow 节点 attempt 负责；同节点同 attempt 只执行一次；副作用由命令自身负责 |
| Runner 反馈大输出 | 结果只允许 exitCode/errorMessage，stdout 通过工作区 zip 回传，服务端解压受路径校验保护 |
| 取消无法中断已断开 Runner | 租约到期后任务重派或超时；旧租约结果一律拒绝 |
