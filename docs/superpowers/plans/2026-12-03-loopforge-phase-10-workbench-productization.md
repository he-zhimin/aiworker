# LoopForge Phase 10: 运行工作台与产品化 实施计划

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 提供运行工作台（DAG/事件/尝试/门禁/产物/checkpoint/文件/SCM/终端）、需求交付详情、通知治理与系统生命周期信息，使用户无需手工 SQL/API 完成一次需求→MR 交付。

**Architecture:** 后端新增 `Runner` 无关的只读聚合 API（`RunWorkbenchController` + `RunScmService` + `RunTerminalService`）；通知落库并做去重/偏好/保留期；系统生命周期暴露版本、迁移历史与升级/回退事件。前端新增运行工作台、需求页与通知中心，沿用现有 Vue 3 + axios + i18n 结构。

**Tech Stack:** Java 21、Spring Boot 3.5.16、MyBatis-Plus、Flyway、Vue 3、TypeScript、Vite、Vitest。

**Spec:** `docs/superpowers/specs/2026-12-02-loopforge-full-alignment-design.md`（Phase 10 节）

## Global Constraints

- JDK 21 显式；Maven 串行、真实退出码；前端改完必须 `pnpm lint:check`、`pnpm test`、`pnpm build`。
- 不提交/推送；迁移从 V221 起三方言同步。
- 新能力默认不改变旧行为；旧 API/SSE/渠道语义不变。
- 所有读接口服务端权限校验；跨工作区一律 404。
- 终端默认 fail-closed：仅通过沙箱执行；`aiworker.sandbox.enabled=false` 时明确报错，绝不回退宿主执行。
- 审计写入操作者、runId、目标与结果；不记录命令明文（记录 SHA-256 与截断摘要）。

---

### Task 10.1: 通知治理（落库、去重、偏好、保留期）

**Files:**
- Create: `com/aiworker/notification/model/NotificationEntity.java`
- Create: `com/aiworker/notification/model/NotificationPreferenceEntity.java`
- Create: `com/aiworker/notification/repository/NotificationMapper.java`
- Create: `com/aiworker/notification/repository/NotificationPreferenceMapper.java`
- Create: `com/aiworker/notification/service/NotificationService.java`
- Modify: `com/aiworker/notification/NotificationController.java`
- Create: `db/migration/*/V221__notification_governance.sql`
- Test: `NotificationServiceTest`

**Rules:**
- 通知行：`workspace_id, user_id, category, severity, title, body, resource_type, resource_id, dedupe_key, status(unread/read/dismissed), create_time, read_at, expires_at`；唯一键 `(workspace_id,user_id,dedupe_key)`。
- `publish`: 已存在则刷新 `create_time/body`，若已 read/dismissed 则重置为 unread（去重不刷屏）。
- 偏好：`(workspace_id,user_id,category)` → `muted, digest_mode(immediate/daily/off)`；muted 分类不落库。
- 接口：`GET /api/v1/notifications`（分页/状态过滤）、`GET /unread-count`、`POST /{id}/read`、`POST /read-all`、`POST /{id}/dismiss`、`GET/PUT /preferences`；保留既有 `GET /summary`。
- 保留期 `aiworker.notification.retention-days:30`，`@Scheduled` 清理。
- 工作流失败时写入 `workflow_run_failed` 通知（dedupe `run-failed:{runId}`）：`triggered_by=user:<id>` 只发给该用户；其余来源发给工作区成员（DB 查询，不硬编码名单，空名单跳过）。

- [x] **Step 1: 写失败测试** — 去重只留一行；read 后再 publish 回到 unread；muted 分类不写；跨用户不可见；偏好保存/读取；保留期清理。
- [x] **Step 2: 迁移 + 实体 + 服务 + 控制器；聚焦测试绿。****

---

### Task 10.2: 工作台只读聚合 API

**Files:**
- Create: `com/aiworker/workflow/api/RunWorkbenchController.java`
- Create: `com/aiworker/workflow/api/RunScmService.java`
- Create: `com/aiworker/workflow/api/RunTerminalService.java`
- Modify: `WorkflowArtifactController`（list/content 放宽到 viewer）
- Test: `RunWorkbenchControllerTest`（MockMvc）、`RunScmServiceTest`

**Endpoints（均校验 `X-Workspace-Id` + run 归属）：**
- `GET /api/v1/workflows/runs/{runId}/graph`（viewer）：快照图 JSON。
- `GET /api/v1/workflows/runs/{runId}/events?afterSeq=`（viewer）：事件增量，limit ≤500。
- `GET /api/v1/workflows/runs/{runId}/attempts`（viewer）。
- `GET /api/v1/workflows/runs/{runId}/checkpoints`（viewer）；`POST /checkpoints`、`POST /checkpoints/{id}/restore`（admin）。
- `GET /api/v1/workflows/runs/{runId}/files?path=`（viewer）：目录列表（name/type/size）。
- `GET /api/v1/workflows/runs/{runId}/files/content?path=`（viewer）：文本 ≤256KB，二进制 415。
- `GET /api/v1/workflows/runs/{runId}/scm`（viewer）：`git status -sb`、`git diff --stat`、`git log -5`，非仓库返回 `repository:false`。
- `POST /api/v1/workflows/runs/{runId}/terminal`（admin）：沙箱执行命令，超时上限 120s，审计 `workflow.run.terminal.exec`。

- [x] **Step 1: 写失败测试** — 跨工作区 404；事件 afterSeq 生效；文件路径逃逸被拒；scm 非仓库不报错；终端在沙箱关闭时报错且不执行。
- [x] **Step 2: 实现服务/控制器；聚焦测试绿。****

---

### Task 10.3: 系统生命周期（版本、迁移、升级/回退记录）

**Files:**
- Create: `com/aiworker/system/model/SystemLifecycleEventEntity.java`
- Create: `com/aiworker/system/repository/SystemLifecycleEventMapper.java`
- Create: `com/aiworker/system/service/SystemLifecycleService.java`
- Create: `com/aiworker/system/controller/SystemLifecycleController.java`
- Create: `db/migration/*/V222__system_lifecycle.sql`
- Create: `com/aiworker/cli/SystemInfoCommand.java`
- Test: `SystemLifecycleServiceTest`

**Rules:**
- `GET /api/v1/system/version`（已登录）：`appVersion, schemaVersion, runnerProtocolVersions, javaVersion`；Flyway 可选注入，缺失时 `schemaVersion=unknown`。
- `GET /api/v1/system/migrations`（admin）：Flyway `info().all()` 的 version/description/state/installedOn。
- `POST /api/v1/system/lifecycle-events`（admin）：`{eventType: install|upgrade|rollback|migration, fromVersion, toVersion, status, note}` 落库并审计。
- `GET /api/v1/system/lifecycle-events`（admin）：最近 50 条。
- CLI `--cli.command=system-info` 输出版本/迁移摘要（供脚本使用）。

- [x] **Step 1: 写失败测试** — 事件记录/排序；非法 eventType 拒绝；版本接口在无 Flyway 时降级。
- [x] **Step 2: 实现；聚焦测试绿。**（8 单测 + 5 REST 验收，MVN_EXIT=0）

---

### Task 10.4: 前端运行工作台

**Files:**
- Create: `aiworker-ui/src/views/workbench/RunWorkbench.vue`
- Create: `aiworker-ui/src/views/workbench/types.ts`
- Create: `aiworker-ui/src/views/workbench/components/*.vue`（Graph/Timeline/Events/Checkpoints/Files/Scm/Terminal）
- Modify: `aiworker-ui/src/api/index.ts`（`runWorkbenchApi` + 类型）
- Modify: `aiworker-ui/src/router/index.ts`（`/runs/:runId`）
- Modify: `aiworker-ui/src/views/Workflows.vue`（运行行跳转工作台，移除内联步骤详情）
- Modify: `aiworker-ui/src/i18n/locales/{zh-CN,en-US}.ts`
- Test: `aiworker-ui/src/api/__tests__/runWorkbench.test.ts`

**Behavior:**
- 顶部：运行状态/工作流/耗时/重试返工统计；操作：恢复、取消、创建 checkpoint（admin）。
- Tabs：图（SVG 节点状态）、时间线（attempt/rework）、事件（2s 轮询 afterSeq + 类型过滤）、检查点（列表/创建/恢复）、文件（目录+预览）、SCM（分支/变更/提交）、终端（命令 REPL，admin）。
- 所有错误显示后端消息（含业务 id），不吞异常。

- [x] **Step 1: 写 API client + 类型；vitest 覆盖请求路径/参数。**（`src/api/__tests__/runWorkbench.test.ts`）
- [x] **Step 2: 实现页面与路由；lint/test/build 全绿。**（ESLint 0 error；vitest 162/162；vue-tsc 0 error；vite build exit 0）

---

### Task 10.5: 需求交付页与通知中心

**Files:**
- Create: `aiworker-ui/src/views/Requirements.vue`（列表 + 详情抽屉：交付、PR 链接、同步）
- Create: `aiworker-ui/src/views/Notifications.vue`（通知中心 + 偏好面板）
- Modify: `aiworker-ui/src/views/layout/MainLayout.vue`（`/requirements` 导航、铃铛“查看全部通知”）
- Modify: `aiworker-ui/src/api/index.ts`（`requirementApi`、`notificationApi` 扩展）
- Modify: `aiworker-ui/src/router/index.ts`
- Modify: `aiworker-ui/src/i18n/locales/*`
- Test: `aiworker-ui/src/api/__tests__/{requirements,notifications}.test.ts`

**Behavior:**
- 需求页：创建、列表、详情、添加交付、同步 MR 状态；空状态与错误文案完整。
- 通知中心：未读数、列表、单条/全部已读、忽略、偏好开关（静音/摘要模式），类别从实际数据派生，不硬编码。

- [x] **Step 1: API client + 测试。**
- [x] **Step 2: 页面实现；lint/test/build 全绿。**

---

### Task 10.6: 验收与全量回归

- [x] **Step 1: 后端聚焦回归**（10.1–10.3 测试类）— 31 用例，0 失败，`MVN_EXIT=0`。
- [x] **Step 2: 前端 `lint:check`/`test`/`build`** — ESLint 0 error；vitest 162/162；vue-tsc 0 error；vite build exit 0。
- [x] **Step 3: 全量后端回归** — 5302 用例，0 失败/错误，69 skipped，`MVN_EXIT=0`（17:35）。
- [x] **Step 4: 更新路线图 row 10 + 执行记录，不提交。**

---

## Phase 10 执行记录（2026-12-03）

- 后端：`NotificationController` 扩展及通知治理服务/迁移（V221）；`RunWorkbenchController` + `RunScmService` + `RunTerminalService`；`SystemLifecycleService/Controller` 及迁移（V222）。迁移三方言同步，未修改已应用迁移。
- 前端：新增 `/runs/:runId`、`/requirements`、`/notifications` 路由与页面；工作台含 graph/timeline/events/checkpoints/files/scm/terminal 七个面板；`Workflows.vue` 运行行改为跳转工作台并移除内联详情；MainLayout 增加“需求”导航与铃铛“查看全部通知”。
- 契约：终端 fail-closed（沙箱关闭时报错、不回退宿主）；文件路径复用 run workspace 包含校验；跨工作区 404；错误文案透传后端业务 id。
- 验证证据：聚焦回归 31/31；全量回归 5302/5302（69 skipped）；前端 lint/test/typecheck/build 全绿。vite build 首次因 `src/types/components.d.ts` 生成竞态报 `UNKNOWN`，重试通过（非代码问题）。
- 未提交：按约束保持工作区变更未 commit/push。

---

## Risks and Known Limits

| Risk | Handling |
|---|---|
| 交互终端安全 | 仅沙箱执行，默认关闭沙箱即拒绝；审计命令哈希；超时/输出上限 |
| SCM 命令注入 | 固定命令 + `ProcessBuilder` 参数数组，不经 shell；工作目录限定 run workspace |
| 文件浏览泄露 | 复用 `RunWorkspaceLayout` 包含校验；不跟随符号链接；跨工作区 404 |
| 通知刷屏 | 唯一 dedupe_key + 用户偏好静音 + 保留期 |
| 升级/回退真实编排 | 本阶段交付版本/迁移可见性与生命周期审计；实际二进制替换沿用部署脚本，不自动执行 |
