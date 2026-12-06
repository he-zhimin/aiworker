# Phase 6：工作区人类权限、沙箱信任模型与凭证隔离 实施计划

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 让工作区人类角色真正生效（viewer 不可写、跨项目拒绝），引入可选的沙箱信任等级（sandbox-only 时任意命令只允许在沙箱内执行），并把 git/PR 凭证收敛到可在 workspace/project 维度解析的注入规范，同时阻止凭证泄漏进 agent 子进程。

**Architecture:** 三块彼此独立：
1. 权限：`WorkspaceAccessInterceptor` 在开关 `aiworker.workspace.rbac.enabled` 打开后按 `aiworker_workspace_member` 角色判定；开关默认关闭，完全保持旧行为。写接口补齐 `member` 注解，项目/需求按业务域所属 workspace 校验。
2. 沙箱信任：`SandboxProperties` 增加 `trust-mode`（`local` 默认 / `sandbox-only`）；sandbox-only 下 `execute_shell_command`、`execute_code` 与子代理默认拒绝宿主机执行，而不是静默回退。
3. 凭证：新增 `CredentialResolver` 按 project → workspace → global 的优先级读取环境凭证；git checkout 与 PR 交付使用它；`AcpStdioClient` 继承环境时剥离敏感键。

**Tech Stack:** Java 21、Spring Boot 3.5.16、MyBatis-Plus、JUnit 5、Mockito、spring-test（MockHttpServletRequest）。

**Spec:** `docs/superpowers/specs/2026-12-02-loopforge-full-alignment-design.md`（Phase 6 节）

## Global Constraints

- 使用 JDK 21：`JAVA_HOME="/d/Software Install Package/Java/jdk-21"`。
- Maven 串行执行，构建期间不修改源码；报告真实退出码（`; echo "MVN_EXIT=$?"`），不用 `-q` 或管道掩盖失败。
- 不提交代码。
- 不新增数据库迁移；不修改已应用迁移。
- 新能力默认关闭或保持旧行为：`aiworker.workspace.rbac.enabled=false`、`aiworker.sandbox.trust-mode=local`。
- 保留现有 API、SSE 事件名、渠道行为、审批与审计语义。
- 跨租户/跨项目访问返回 not-found（404），消息带实际 id 与 workspaceId。
- token 只经环境或请求头注入，不写入日志、argv、URL 或 agent 可见环境。
- 前端不在本 Phase 范围。

---

### Task 6.1：工作区成员角色校验（viewer 不可写）

**Files:**
- Modify: `aiworker-server/src/main/java/com/aiworker/config/WorkspaceAccessInterceptor.java`
- Modify: `aiworker-server/src/main/resources/application.yml`（`aiworker.workspace.rbac.enabled`）
- Modify: `aiworker-server/src/main/java/com/aiworker/agent/controller/AgentController.java`（chat/execute 改 `member`）
- Modify: `aiworker-server/src/main/java/com/aiworker/codeproject/api/CodeProjectController.java`
- Modify: `aiworker-server/src/main/java/com/aiworker/codeproject/service/CodeProjectService.java`
- Modify: `aiworker-server/src/main/java/com/aiworker/requirement/RequirementService.java`
- Modify: `aiworker-server/src/main/java/com/aiworker/requirement/RequirementDeliveryService.java`
- Test: `aiworker-server/src/test/java/com/aiworker/config/WorkspaceAccessInterceptorTest.java`（新建）
- Test: `aiworker-server/src/test/java/com/aiworker/codeproject/service/CodeProjectServiceWorkspaceTest.java`（新建）
- Test: `aiworker-server/src/test/java/com/aiworker/requirement/RequirementServiceTest.java`（补跨工作区项目）
- Test: `aiworker-server/src/test/java/com/aiworker/requirement/RequirementDeliveryServiceTest.java`（补跨工作区项目）

**Interfaces:**
- Produces: `new WorkspaceAccessInterceptor(AuthService, WorkspaceService, boolean rbacEnabled)`；保留 1 参构造（`rbacEnabled=false`）供既有测试与旧装配。
- Produces: `CodeProjectService.requireInWorkspace(Long projectId, long workspaceId)`、`CodeProjectService.requireDomainInWorkspace(Long domainId, long workspaceId)`。
- Consumes: `WorkspaceService.hasPermissionCached(workspaceId, userId, minRole)`；`WorkspaceDefaults.orDefault(Long)`；`BusinessDomainEntity.workspaceId`。

**行为定义：**
- 开关关闭：与现状字节级一致（viewer/member 放行；admin/owner 仅全局管理员）。
- 开关打开：全局管理员直接放行；其余按 `aiworker_workspace_member.role` 与 `roleLevel` 比较；无成员行 → 403，消息含 `minRole=..., workspaceId=..., username=...`。
- workspaceId 取 `X-Workspace-Id`，缺失或非法时回落 `WorkspaceDefaults.orDefault(null)`。
- `CodeProjectController`：list/get `viewer`；create/update/delete `member`；按 `businessDomainId → aiworker_business_domain.workspaceId` 校验，不符返回 404。
- `RequirementService.create` 的 `projectId` 非空时校验项目属于当前 workspace（含未删除）；`RequirementDeliveryService.open` 对项目做同样校验。

- [x] **Step 1：写拦截器失败测试**

`WorkspaceAccessInterceptorTest` 用 `MockHttpServletRequest`/`MockHttpServletResponse` 与 Mockito，用例：
1. `rbacDisabled_viewerPassesMemberEndpoint`
2. `rbacEnabled_viewerDeniedOnMemberEndpoint`（403）
3. `rbacEnabled_viewerPassesViewerEndpoint`
4. `rbacEnabled_memberPassesMemberEndpoint`
5. `rbacEnabled_nonMemberDeniedWithActionableMessage`（body 含 `workspaceId=9` 与用户名）
6. `rbacEnabled_workspaceAdminPassesAdminEndpoint`（无全局管理员）
7. `rbacEnabled_globalAdminBypassesMembership`
8. `missingHeaderFallsBackToDefaultWorkspace`（断言用 `WorkspaceDefaults.id()`）

- [x] **Step 2：运行确认失败**

Run: `JAVA_HOME="/d/Software Install Package/Java/jdk-21" mvn -pl aiworker-server -Dtest=WorkspaceAccessInterceptorTest test -B > /tmp/p6-1a.log 2>&1; echo "MVN_EXIT=$?"`
Expected: 编译失败（无 3 参构造/新行为），`MVN_EXIT=1`。

- [x] **Step 3：最小实现拦截器与配置**

- `WorkspaceAccessInterceptor` 增加 `WorkspaceService` 依赖与 `rbacEnabled` 字段；1 参构造委托 3 参（false）。
- 打开时用 `hasPermissionCached`；403 消息统一 JSON（`code`/`msg`/`data`），`msg` 含最低角色、workspaceId、用户名。
- `application.yml` 在 `aiworker.workspace` 下加：
  ```yaml
  rbac:
    # 打开后按 aiworker_workspace_member 角色校验 @RequireWorkspaceRole。
    # 默认关闭以保持旧行为（任意登录账号可写）。
    enabled: ${AIWORKER_WORKSPACE_RBAC_ENABLED:false}
  ```

- [x] **Step 4：运行拦截器测试**

Run: 同上。Expected: 8/8 通过，`MVN_EXIT=0`。

- [x] **Step 5：写跨项目失败测试**

`CodeProjectServiceWorkspaceTest`：
- 跨 workspace 的 `requireInWorkspace` 抛 404，消息含 `projectId=` 与 `workspaceId=`；
- 同 workspace 返回实体；
- `requireDomainInWorkspace` 对不存在/跨库域抛 404。

`RequirementServiceTest` 增加：`projectId` 指向其他 workspace 的项目 → 404 且消息含 projectId。
`RequirementDeliveryServiceTest` 增加：项目业务域属于其他 workspace → 404。

- [x] **Step 6：运行确认失败**

Run: `JAVA_HOME="/d/Software Install Package/Java/jdk-21" mvn -pl aiworker-server -Dtest=CodeProjectServiceWorkspaceTest,RequirementServiceTest,RequirementDeliveryServiceTest test -B > /tmp/p6-1b.log 2>&1; echo "MVN_EXIT=$?"`
Expected: 编译失败/断言失败，`MVN_EXIT=1`。

- [x] **Step 7：最小实现**

- `CodeProjectService` 注入 `BusinessDomainMapper`，实现两个 `require*` 方法（404 消息带 id）。
- `CodeProjectController` 补注解与 `X-Workspace-Id` 头；list 按域校验，get/update/delete 按项目校验。
- `RequirementService` 注入 `CodeProjectMapper`、`BusinessDomainMapper`，`create` 校验 `projectId`。
- `RequirementDeliveryService` 注入 `BusinessDomainMapper`，`open` 校验项目所属域。
- 更新受构造器影响的既有测试装配（显式 new 的地方）。

- [x] **Step 8：运行 Task 6.1 全部测试**

Run: `JAVA_HOME="/d/Software Install Package/Java/jdk-21" mvn -pl aiworker-server -Dtest=WorkspaceAccessInterceptorTest,CodeProjectServiceWorkspaceTest,CodeProjectServiceTest,RequirementServiceTest,RequirementDeliveryServiceTest,RequirementControllerTest,TeamControllerTest test -B > /tmp/p6-1c.log 2>&1; echo "MVN_EXIT=$?"`
Expected: 全部通过，`MVN_EXIT=0`。

---

### Task 6.2：沙箱信任等级（sandbox-only）

**Files:**
- Modify: `aiworker-server/src/main/java/com/aiworker/sandbox/SandboxProperties.java`
- Modify: `aiworker-server/src/main/resources/application.yml`（`aiworker.sandbox.trust-mode`）
- Modify: `aiworker-server/src/main/java/com/aiworker/tool/builtin/ShellExecuteTool.java`
- Modify: `aiworker-server/src/main/java/com/aiworker/tool/builtin/CodeExecuteTool.java`
- Modify: `aiworker-server/src/main/java/com/aiworker/tool/builtin/DelegateAgentTool.java`
- Test: `aiworker-server/src/test/java/com/aiworker/sandbox/SandboxTrustModeTest.java`（新建）
- Test: `aiworker-server/src/test/java/com/aiworker/tool/builtin/ShellExecuteToolTrustModeTest.java`（新建）
- Test: `aiworker-server/src/test/java/com/aiworker/tool/builtin/CodeExecuteToolTrustModeTest.java`（新建）
- Test: `aiworker-server/src/test/java/com/aiworker/tool/builtin/DelegateAgentToolDenyListTest.java`（补 sandbox-only 用例）

**Interfaces:**
- Produces: `SandboxProperties.trustMode`（`Local`/`SandboxOnly` 枚举）；`hostExecutionAllowed()`、`sandboxRequired()`。
- Produces: `ShellExecuteTool`/`CodeExecuteTool` 在 sandbox-only 且沙箱未启用时返回结构化错误，不启动宿主进程。
- Produces: `DelegateAgentTool.deniedToolsForChild()` 在 sandbox-only 时追加 `execute_shell_command`、`execute_code`。

**行为定义：**
- 默认 `local`：现有行为不变（沙箱启用走沙箱，否则宿主执行）。
- `sandbox-only`：
  - 沙箱启用：与现状一致。
  - 沙箱未启用：shell/code 工具返回错误 JSON，包含 `tool=`、`trustMode=sandbox-only`、`sandboxEnabled=false`；不创建任何宿主进程。
  - 子代理默认 deny 两个执行工具（operator 通过 `aiworker.delegation.child-denied-tools` 无法解除，风险姿态取严）。

- [x] **Step 1：写失败测试**

- `SandboxTrustModeTest`：默认 `Local`；`SandboxOnly` 下 `hostExecutionAllowed()==false`、`sandboxRequired()==true`；启用沙箱时 `hostExecutionAllowed()==false`。
- `ShellExecuteToolTrustModeTest`：temp 目录 + `SandboxProperties` 设 sandbox-only、`SandboxService=null`；执行 `touch <marker>`（Windows 用 `echo x > marker`），断言返回 JSON 含 `trust mode` 且 marker 不存在。
- `CodeExecuteToolTrustModeTest`：同包注入 sandbox-only 属性，`execute_code("bash","echo x > marker")` 返回错误且 marker 不存在。
- `DelegateAgentToolDenyListTest` 增量：sandbox-only 时 deny 集合含两个执行工具；local 时不含。

- [x] **Step 2：运行确认失败**

Run: `JAVA_HOME="/d/Software Install Package/Java/jdk-21" mvn -pl aiworker-server -Dtest=SandboxTrustModeTest,ShellExecuteToolTrustModeTest,CodeExecuteToolTrustModeTest,DelegateAgentToolDenyListTest test -B > /tmp/p6-2a.log 2>&1; echo "MVN_EXIT=$?"`
Expected: `MVN_EXIT=1`。

- [x] **Step 3：最小实现**

- `SandboxProperties`：`public enum TrustMode { Local, SandboxOnly }`、字段默认 `Local`、getter/setter、`hostExecutionAllowed()`、`sandboxRequired()`。
- `application.yml`：`trust-mode: ${AIWORKER_SANDBOX_TRUST_MODE:local}`。
- `ShellExecuteTool`：在 `sandboxProperties.isEnabled()` 分支之前插入 sandbox-only 守卫，返回含 `error` 的 JSON。
- `CodeExecuteTool`：包级 `@Autowired(required=false) SandboxProperties sandboxProperties = new SandboxProperties();`，`execute_code` 开头守卫。
- `DelegateAgentTool`：包级注入 `SandboxProperties`；`deniedToolsForChild()` 在 `sandboxRequired()` 时并入两个执行工具名。

- [x] **Step 4：运行 Task 6.2 测试**

Run: `JAVA_HOME="/d/Software Install Package/Java/jdk-21" mvn -pl aiworker-server -Dtest=SandboxTrustModeTest,ShellExecuteToolTrustModeTest,CodeExecuteToolTrustModeTest,DelegateAgentToolDenyListTest,SandboxWiringTest,ShellExecuteToolShellSelectionTest test -B > /tmp/p6-2b.log 2>&1; echo "MVN_EXIT=$?"`
Expected: 全部通过，`MVN_EXIT=0`。

---

### Task 6.3：凭证注入规范与隔离

**Files:**
- Create: `aiworker-server/src/main/java/com/aiworker/common/security/SecretEnvFilter.java`
- Create: `aiworker-server/src/main/java/com/aiworker/security/credentials/CredentialResolver.java`
- Modify: `aiworker-server/src/main/java/com/aiworker/workflow/runtime/RunRepositoryService.java`
- Modify: `aiworker-server/src/main/java/com/aiworker/requirement/RequirementDeliveryService.java`
- Modify: `aiworker-server/src/main/java/com/aiworker/acp/client/AcpStdioClient.java`
- Modify: `aiworker-server/src/main/java/com/aiworker/tool/builtin/ShellExecuteTool.java`（复用过滤器）
- Test: `aiworker-server/src/test/java/com/aiworker/common/security/SecretEnvFilterTest.java`（新建）
- Test: `aiworker-server/src/test/java/com/aiworker/security/credentials/CredentialResolverTest.java`（新建）
- Test: `aiworker-server/src/test/java/com/aiworker/acp/client/AcpStdioClientEnvTest.java`（新建）
- Test: `aiworker-server/src/test/java/com/aiworker/requirement/RequirementDeliveryServiceTest.java`（补 token 解析用例）
- Test: `aiworker-server/src/test/java/com/aiworker/workflow/runtime/RunRepositoryServiceTest.java`（补 workspace token 用例）

**Interfaces:**
- Produces: `SecretEnvFilter.isSensitiveKey(String)`、`SecretEnvFilter.stripSensitive(Map<String,String>)`（原地/返回同一 map）。
- Produces: `CredentialResolver`（`@Component`）：
  - `String gitToken(long workspaceId)`：`AIWORKER_GIT_TOKEN_WS_<id>` → `AIWORKER_GIT_TOKEN` → `null`
  - `String prToken(long workspaceId, long projectId)`：`AIWORKER_PR_TOKEN_PROJECT_<id>` → `AIWORKER_PR_TOKEN_WS_<id>` → `AIWORKER_PR_TOKEN` → `null`
  - 公共构造 `CredentialResolver(Function<String,String> env)` 供测试注入。
- Produces: `AcpStdioClient.prepareEnvironment(Map inherited, Map overrides)`：先剥离继承环境敏感键，再叠加 overrides（overrides 中的显式键保留）。

**行为定义：**
- git checkout 使用 `gitToken(workspaceId)`，不再直接读全局变量。
- PR 创建/同步使用 `prToken(workspaceId, projectId)`；空值转 `""`。
- ACP 子进程只剥离“继承的”敏感键；显式 envOverrides 保留。

- [x] **Step 1：写失败测试**

- `SecretEnvFilterTest`：`AIWORKER_GIT_TOKEN`、`AWS_SECRET_ACCESS_KEY`、`DB_PASSWORD`、`GITHUB_CREDENTIALS` 被剥离；`PATH`、`HOME` 保留。
- `CredentialResolverTest`：project 优先于 workspace 优先于 global；全空返回 null；空字符串视为缺失。
- `AcpStdioClientEnvTest`：继承的 `AIWORKER_GIT_TOKEN` 被剥离；overrides 中显式 `AIWORKER_GIT_TOKEN` 保留；`NODE_OPTIONS` 始终移除。
- `RequirementDeliveryServiceTest`：stub provider 捕获 token，断言 project 级变量优先。
- `RunRepositoryServiceTest`：本地 file:// 场景不变；新增用例断言 checkout 传入 workspace 级 token（用可注入 resolver + 记录型 GitCommandRunner 替身，或校验 resolver 优先级已由单测覆盖）。

- [x] **Step 2：运行确认失败**

Run: `JAVA_HOME="/d/Software Install Package/Java/jdk-21" mvn -pl aiworker-server -Dtest=SecretEnvFilterTest,CredentialResolverTest,AcpStdioClientEnvTest,RequirementDeliveryServiceTest,RunRepositoryServiceTest test -B > /tmp/p6-3a.log 2>&1; echo "MVN_EXIT=$?"`
Expected: `MVN_EXIT=1`。

- [x] **Step 3：最小实现**

- 新建 `SecretEnvFilter`（键含 `KEY|SECRET|TOKEN|PASSWORD|CREDENTIAL`，忽略大小写）。
- 新建 `CredentialResolver`（默认构造 + 可注入 `Function<String,String>`）。
- `RunRepositoryService`：新增 5 参 `@Autowired` 构造（含 resolver）；4 参构造委托 `new CredentialResolver()`；`checkout` 改 `credentials.gitToken(workspaceId)`。
- `RequirementDeliveryService`：构造注入 `BusinessDomainMapper`（Task 6.1）与 `CredentialResolver`；`token(workspaceId, projectId)`。
- `AcpStdioClient.spawn`：抽取 `prepareEnvironment`，先 `SecretEnvFilter.stripSensitive(inherited)`、移除 `NODE_OPTIONS`，再 `putAll(overrides)`；`enrichPath` 保持在使用前。
- `ShellExecuteTool` 改用 `SecretEnvFilter.stripSensitive(pb.environment())`，行为不变。

- [x] **Step 4：运行 Task 6.3 测试**

Run: `JAVA_HOME="/d/Software Install Package/Java/jdk-21" mvn -pl aiworker-server -Dtest=SecretEnvFilterTest,CredentialResolverTest,AcpStdioClientEnvTest,RequirementDeliveryServiceTest,RunRepositoryServiceTest,ShellExecuteToolTrustModeTest test -B > /tmp/p6-3b.log 2>&1; echo "MVN_EXIT=$?"`
Expected: 全部通过，`MVN_EXIT=0`。

---

### Task 6.4：端到端验收、文档与全量回归

**Files:**
- Test: `aiworker-server/src/test/java/com/aiworker/security/Phase6TrustAcceptanceTest.java`（新建）
- Modify: 本文件、`docs/superpowers/plans/2026-12-02-loopforge-full-alignment-plan.md`

- [x] **Step 1：写验收测试**

单类（不启 Spring）组合四条验收：
1. RBAC 打开时 viewer 写请求 403，member 通过（复用拦截器构造）。
2. 跨 workspace 的项目不能被需求交付（RequirementDeliveryService + mock 域/项目）。
3. sandbox-only 且无沙箱时 shell 工具失败关闭，宿主无副作用文件。
4. ACP 继承环境中不出现 `AIWORKER_GIT_TOKEN`/`AIWORKER_PR_TOKEN`。

- [x] **Step 2：运行验收与聚焦回归**

Run: `JAVA_HOME="/d/Software Install Package/Java/jdk-21" mvn -pl aiworker-server -Dtest=Phase6TrustAcceptanceTest,WorkspaceAccessInterceptorTest,CodeProjectServiceWorkspaceTest,RequirementServiceTest,RequirementDeliveryServiceTest,RequirementControllerTest,SandboxTrustModeTest,ShellExecuteToolTrustModeTest,CodeExecuteToolTrustModeTest,DelegateAgentToolDenyListTest,SecretEnvFilterTest,CredentialResolverTest,AcpStdioClientEnvTest test -B > /tmp/p6-4a.log 2>&1; echo "MVN_EXIT=$?"`
Expected: 全部通过，`MVN_EXIT=0`。

- [x] **Step 3：全量回归**

Run: `JAVA_HOME="/d/Software Install Package/Java/jdk-21" mvn -pl aiworker-server test -B > /tmp/p6-full.log 2>&1; echo "MVN_EXIT=$?"`
Expected: 0 failures、0 errors，真实 `MVN_EXIT=0`（基线 5076）。

- [x] **Step 4：更新记录**

- 本文件勾选任务，记录真实用例数与退出码。
- Master Roadmap 实施状态表 Phase 6 → 已完成。
- 记录未纳入本 Phase 的遗留：MCP `headers_json/env_json` 仍明文（读接口脱敏），列入 Phase 8 凭证加密；`execute_code` 无沙箱执行路径，sandbox-only 下直接禁用。

---

## Phase 6 验收门禁

- [x] `aiworker.workspace.rbac.enabled=true` 时 viewer 对 `member` 写接口返回 403；member 通过；全局管理员绕过。
- [x] 项目/需求/交付按业务域 workspace 校验，跨库 id 返回 404 且消息含实际 id。
- [x] `trust-mode=sandbox-only` 且沙箱未启用时，shell/code 工具失败关闭且无宿主副作用；子代理默认不可调用执行工具。
- [x] git/PR token 按 project → workspace → global 解析；ACP 子进程继承环境不含敏感键。
- [x] 默认配置（rbac=false、trust-mode=local）下既有测试与行为不变。
- [x] 全量 `mvn -pl aiworker-server test` 真实退出码 0；未提交。

## 自检清单

- 每个 Task 有失败测试、真实命令、预期失败原因、最小实现；无 TBD/TODO。
- 无新增迁移；无 DDL 变更。
- 未修改前端。

---

## Task 6.4 执行记录（2026-12-03）

- 验收测试：`Phase6TrustAcceptanceTest` 4/4 通过（RBAC 写权限、跨工作区交付拒绝、sandbox-only 失败关闭、ACP 继承环境无 token）。
- 聚焦回归：13 个测试类合计 62/62，`MVN_EXIT=0`（`aiworker-server/target/p6-4a.log`）。
- 全量回归：`mvn -pl aiworker-server test -B` → Tests run: 5116, Failures: 0, Errors: 0, Skipped: 69，`BUILD SUCCESS`，`MVN_EXIT=0`（基线 5076，新增 40 个用例）。
- Task 6.1 聚焦：60/60（含 `RequirementAcceptanceTest` 3/3、`TeamControllerTest` 17/17），`MVN_EXIT=0`。
- Task 6.2 聚焦：21/21，`MVN_EXIT=0`。
- Task 6.3 聚焦：24/24，`MVN_EXIT=0`。
- 实现要点：
  - `SandboxProperties.hostExecutionAllowed()` = 沙箱未启用且 `trustMode=Local`；`sandboxRequired()` = `SandboxOnly`。
  - `execute_code` 无沙箱执行路径，`sandbox-only` 下无论沙箱是否启用都直接失败关闭。
  - `RunRepositoryService` 保留 4 参构造（测试与旧装配），新增 5 参 `@Autowired` 构造注入 `CredentialResolver`。
  - `AcpStdioClient.prepareEnvironment`：先剥离继承的敏感键，再叠加显式 overrides，最后始终移除 `NODE_OPTIONS`；`overrides` 中的显式凭证不会被过滤器抹掉。
- 未纳入本 Phase 的遗留：
  - MCP `headers_json/env_json` 仍为明文（读接口已脱敏），凭证加密列入 Phase 8。
  - `execute_code` 在 `sandbox-only` 下直接禁用，而非改走沙箱（执行链路只支持宿主）。
- 未提交。
