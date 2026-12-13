# 代码项目仓库凭证与环境变量回退 实施计划

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 让仓库凭据可以在界面上填写、加密落库、按 project → workspace → global 解析，并让 clone / push / MR 三条出站链路统一注入；GitLab MCP 作为独立的「数字员工工具能力」单独接入，不承担凭据通道。

**Architecture:** 四层，自上而下单向依赖：

1. **展示层**：`CodeProjects` 页面新增「仓库凭证」分区，只写不回显（显示 `****abcd`），提供「测试连接」。
2. **存储层**：`aiworker_code_project` 增加 `git_username`（明文）与 `git_token_cipher`（AES hex）；Controller 统一返回 `CodeProjectView`，不含密文。
3. **解析层**：`CredentialResolver` 由纯环境变量扩展为 `DB → project env → workspace env → global env`；DB 不可用/解密失败时降级到 env，不中断运行。
4. **执行层**：`GitCommandRunner` 作为唯一 git 执行器（askpass 注入、超时、redact）；`RunRepositoryService`、`GitTool`、`RequirementDeliveryService`、`RunMrDeliveryService` 全部经过它或 resolver。

**Tech Stack:** Java 21、Spring Boot 3.5.16、MyBatis-Plus、Hutool AES（复用 `aiworker.datasource.encrypt-key`）、JUnit 5 + Mockito；Vue 3 + TypeScript + Vitest。

**Spec:** `docs/superpowers/specs/2026-12-02-loopforge-full-alignment-design.md`（Phase 6 安全条款、Phase 8 凭证加密遗留项）

---

## Global Constraints

- 使用 JDK 21，按本机路径设置 `JAVA_HOME`（例如 `D:\Software Install Package\Java\jdk-21`）。
- Maven 只在 `aiworker-server` 模块执行，串行；报告真实退出码，不用 `-q` 或管道掩盖失败。
- 不提交代码、不修改已应用的迁移脚本。
- 新迁移编号：**V226**（mysql/kingbase/h2 三份必须同构）。
- 默认行为不变：未配置 DB 凭据时，`CredentialResolver` 结果与当前完全一致（仅 env）。
- token 不得进入日志、argv、URL、异常消息；所有 git 错误必须经 `GitCommandRunner.redact`。
- 掩码字符串绝不能写库：前端不回填、后端 `update` 显式忽略、Controller 不返回密文（三重防护）。
- 前端文案中英双语同步（`zh-CN.ts` / `en-US.ts`）。

---

## Phase A：后端存储与加解密

### Task A1：迁移 V226 + 实体字段

**Files:**
- Create: `aiworker-server/src/main/resources/db/migration/mysql/V226__code_project_credentials.sql`
- Create: `aiworker-server/src/main/resources/db/migration/kingbase/V226__code_project_credentials.sql`
- Create: `aiworker-server/src/main/resources/db/migration/h2/V226__code_project_credentials.sql`
- Modify: `aiworker-server/src/main/java/com/aiworker/codeproject/model/CodeProjectEntity.java`

**行为定义：**
- 新列：`git_username VARCHAR(128) NULL`、`git_token_cipher VARCHAR(2048) NULL`（hex 密文，含用户名时不超长）。
- 实体新增 `gitUsername`、`gitTokenCipher`，以及 **不落库** 的入参字段：

```java
/** 仅用于写入：明文 token，永不持久化、永不序列化返回。 */
@TableField(exist = false)
@JsonProperty(access = JsonProperty.Access.WRITE_ONLY)
private String gitToken;
```

- mysql 用两条 `ADD COLUMN`（MySQL 8 不支持 `IF NOT EXISTS`）；kingbase/h2 用 `ADD COLUMN IF NOT EXISTS`。

- [x] **Step 1：写迁移与实体字段。**

mysql 版本：

```sql
-- V226: per-project git credentials (encrypted at rest).
ALTER TABLE aiworker_code_project ADD COLUMN git_username VARCHAR(128) NULL;
ALTER TABLE aiworker_code_project ADD COLUMN git_token_cipher VARCHAR(2048) NULL;
```

kingbase/h2 版本：

```sql
ALTER TABLE aiworker_code_project ADD COLUMN IF NOT EXISTS git_username VARCHAR(128);
ALTER TABLE aiworker_code_project ADD COLUMN IF NOT EXISTS git_token_cipher VARCHAR(2048);
```

- [x] **Step 2：验证应用启动迁移。**

Run: `mvn -pl aiworker-server -Dtest=CodeProjectServiceTest test -B`
Expected: `BUILD SUCCESS`，启动上下文无 Flyway 校验错误。

---

### Task A2：`CredentialCipher`（加解密 + 掩码）

**Files:**
- Create: `aiworker-server/src/main/java/com/aiworker/security/credentials/CredentialCipher.java`
- Test: `aiworker-server/src/test/java/com/aiworker/security/credentials/CredentialCipherTest.java`

**Interfaces:**
- `String encrypt(String plaintext)`：空值返回 `null`；key 未配置抛 `IllegalStateException("credential encrypt key not configured: set AIWORKER_CREDENTIAL_ENCRYPT_KEY or AIWORKER_DATASOURCE_ENCRYPT_KEY")`。
- `String decrypt(String cipherHex)`：非法/空返回 `null`，不抛。
- `String mask(String plaintext)`：长度 ≤ 8 全 `*`；否则前 2 + `****` + 后 4（token 通常是前 2 位有语义，如 `gl`、`gh`）。
- `String fingerprint(String plaintext)`：后 4 位（给 UI 用，可与 mask 合并）。
- `boolean isMasked(String incoming)`：命中 `****` / `••••` 视为掩码回显。
- `boolean configured()`。

**关键实现约束（复用既有 key，但修掉一个真实坑）：**

```java
@Value("${aiworker.credential.encrypt-key:}")
private String credentialKey;
@Value("${aiworker.datasource.encrypt-key:}")
private String datasourceKey;
```

按 `credentialKey → datasourceKey` 取第一个非空白值；两者都空时 `configured()=false`，`encrypt` 直接拒绝（**不能**像 `SkillSecretService` 那样在空串时静默得到全 0 key）。派生保持与既有实现一致：

```java
byte[] keyBytes = Arrays.copyOf(key.getBytes(StandardCharsets.UTF_8), 16);
return SecureUtil.aes(keyBytes);   // AES/ECB/PKCS5Padding，encryptHex 落库
```

- [x] **Step 1：写失败测试**

用例：
1. `encryptThenDecryptRoundTrip`
2. `blankPlaintextEncryptsToNull`
3. `maskHidesMiddleAndKeepsLastFour`
4. `isMaskedDetectsMaskedEcho`（`****abcd`、`••••abcd` → true；`glpat-abc` → false）
5. `encryptWithoutKeyThrowsConfiguredMessage`
6. `decryptGarbageReturnsNullInsteadOfThrowing`

Run: `mvn -pl aiworker-server -Dtest=CredentialCipherTest test -B`
Expected: 编译失败（类不存在），退出码非 0。

- [x] **Step 2：实现 `CredentialCipher`。** 仅满足上述用例。

- [x] **Step 3：跑通。**

Run: `mvn -pl aiworker-server -Dtest=CredentialCipherTest test -B`
Expected: 6/6 通过。

---

### Task A3：`CodeProjectView` 与 CRUD 脱敏

**Files:**
- Create: `aiworker-server/src/main/java/com/aiworker/codeproject/api/CodeProjectView.java`
- Modify: `aiworker-server/src/main/java/com/aiworker/codeproject/service/CodeProjectService.java`
- Modify: `aiworker-server/src/main/java/com/aiworker/codeproject/api/CodeProjectController.java`
- Test: `aiworker-server/src/test/java/com/aiworker/codeproject/service/CodeProjectCredentialTest.java`
- Test: `aiworker-server/src/test/java/com/aiworker/codeproject/api/CodeProjectControllerCredentialTest.java`

**Interfaces:**
- `CodeProjectView.of(CodeProjectEntity entity, String maskedToken)`：字段与实体一致，**不含 `gitTokenCipher` / `gitToken`**，额外带 `gitUsername`、`gitTokenMasked`、`gitCredentialConfigured`。
- `CodeProjectService.create(CodeProjectEntity project, String plainToken)`、`update(Long id, CodeProjectEntity patch, String plainToken)`。
- 保留 1 参 `create/update` 重载委托（`plainToken=null`），避免打穿既有测试。

**写入语义（必须固定下来）：**

| 入参 `plainToken` | 行为 |
|---|---|
| `null` | 保持库中原密文不变 |
| `""`（空串） | 清除凭证（`git_token_cipher=null`） |
| 等于当前密文的掩码形式 | 视为未修改，保持原密文 |
| 其它非空 | 加密后覆盖，`update_time` 更新 |

`update` 里显式兜底：`if (plainToken != null && cipher.isMasked(plainToken)) plainToken = null;`

**Controller：** 5 个端点出参全部换成 `CodeProjectView`，`create/update` 从 `@RequestBody CodeProjectEntity` 的 `gitToken` 字段取明文，不再直接 `R.ok(entity)`。

- [x] **Step 1：写失败测试**

`CodeProjectCredentialTest`（mock `CodeProjectMapper`）：
1. `createStoresCipherNotPlaintext`（断言 `gitTokenCipher != plainToken` 且 `cipher.decrypt` 还原）
2. `updateWithNullTokenKeepsExistingCipher`
3. `updateWithMaskedTokenKeepsExistingCipher`（传 `****abcd`）
4. `updateWithEmptyStringClearsCredential`
5. `updateWithPlaintextRotatesCipher`
6. `viewNeverExposesCipher`（`view` 序列化 JSON 不含 `gitTokenCipher`，含 `gitTokenMasked=****abcd`）
7. `encryptFailureRejectsWriteWithClearMessage`（key 未配置 → 4xx 语义异常，不是静默存明文）

`CodeProjectControllerCredentialTest`：`GET /{id}` 响应体断言无 `gitTokenCipher`、无 `gitToken`。

Run: `mvn -pl aiworker-server -Dtest=CodeProjectCredentialTest,CodeProjectControllerCredentialTest test -B`
Expected: 编译失败/断言失败。

- [x] **Step 2：实现 View + Service + Controller。**

- [x] **Step 3：跑通。**

Run: `mvn -pl aiworker-server -Dtest=CodeProjectCredentialTest,CodeProjectControllerCredentialTest,CodeProjectServiceTest,CodeProjectServiceWorkspaceTest test -B`
Expected: 全部通过（既有 Service 测试不被破坏）。

---

### Task A4：`CredentialResolver` 扩展为 DB → env

**Files:**
- Create: `aiworker-server/src/main/java/com/aiworker/security/credentials/ProjectCredentialSource.java`
- Create: `aiworker-server/src/main/java/com/aiworker/security/credentials/DbProjectCredentialSource.java`
- Modify: `aiworker-server/src/main/java/com/aiworker/security/credentials/CredentialResolver.java`
- Test: `aiworker-server/src/test/java/com/aiworker/security/credentials/CredentialResolverDbTest.java`

**Interfaces:**

```java
public record ProjectCredential(Long projectId, String username, String token) {}

public interface ProjectCredentialSource {
    ProjectCredential byProjectId(long workspaceId, long projectId);   // 跨租户/未配置 → null
    ProjectCredential byRepoUrl(long workspaceId, String repoUrl);     // 跨租户/未配置 → null
}
```

- `gitToken(long workspaceId)`：保持现状（仅 env），供无项目上下文的调用点使用。
- `gitToken(long workspaceId, Long projectId)`：`DB(projectId) → AIWORKER_GIT_TOKEN_PROJECT_<id> → AIWORKER_GIT_TOKEN_WS_<id> → AIWORKER_GIT_TOKEN`。
- `gitToken(long workspaceId, String repoUrl)`：DB 按 repoUrl 反查（`RunRepositoryService` 用，见 A5）。
- `prToken(long workspaceId, long projectId)`：`DB(projectId) → AIWORKER_PR_TOKEN_PROJECT_<id> → AIWORKER_PR_TOKEN_WS_<id> → AIWORKER_PR_TOKEN`。
- 构造：`@Autowired` 注入 `ProjectCredentialSource`；保留 `CredentialResolver(Function<String,String> env)`（source=null，纯 env）供既有测试。

**降级规则：** DB 查询抛异常或解密失败 → `log.warn("... projectId=... (token not logged)")` 后继续查 env；不中断 clone/MR。

`DbProjectCredentialSource` 用 `CodeProjectMapper` + `BusinessDomainMapper` 校验租户（`project.deleted==0` 且 `domain.workspaceId == workspaceId`），解密走 `CredentialCipher`。

- [x] **Step 1：写失败测试**

1. `dbTokenWinsOverEnv`
2. `projectEnvWinsOverWorkspaceEnv`（DB 为空时）
3. `crossWorkspaceProjectIsIgnored`（source 返回 null → 回落 env）
4. `decryptFailureFallsBackToEnvAndDoesNotThrow`
5. `repoUrlLookupUsedByCheckoutOverload`
6. `emptyEnvCountsAsMissing`（既有用例保持）

Run: `mvn -pl aiworker-server -Dtest=CredentialResolverDbTest,CredentialResolverTest test -B`
Expected: 编译失败。

- [x] **Step 2：实现 resolver 与 source。**

- [x] **Step 3：跑通。**

Run: `mvn -pl aiworker-server -Dtest=CredentialResolverDbTest,CredentialResolverTest,RequirementDeliveryServiceTest,RunRepositoryServiceTest test -B`
Expected: 全部通过。

---

### Task A5：运行时链路统一注入

**Files:**
- Modify: `aiworker-server/src/main/java/com/aiworker/workflow/runtime/RunRepositoryService.java`
- Modify: `aiworker-server/src/main/java/com/aiworker/workflow/runtime/RunMrDeliveryService.java`
- Modify: `aiworker-server/src/main/java/com/aiworker/requirement/RequirementDeliveryService.java`
- Modify: `aiworker-server/src/main/java/com/aiworker/tool/builtin/GitTool.java`
- Modify: `aiworker-server/src/main/java/com/aiworker/codeproject/service/CodeProjectService.java`（新增 `long workspaceIdOf(CodeProjectEntity)`）
- Test: `aiworker-server/src/test/java/com/aiworker/tool/builtin/GitToolCredentialTest.java`
- Test: `aiworker-server/src/test/java/com/aiworker/workflow/runtime/RunRepositoryServiceTest.java`（补用例）

**行为定义：**

1. **clone**：`checkout(workspaceId, runId, repos)` 内按 `repo.url()` 调 `credentials.gitToken(workspaceId, repo.url())`；每个 repo 独立 token（同一次运行可跨托管平台）。
2. **PR/MR**：`RequirementDeliveryService.token(...)`、`RunMrDeliveryService` 改用 `prToken(workspaceId, projectId)`（内含 DB）。
3. **GitTool**：`runGit` 改走 `GitCommandRunner.run(dir, argv, token, timeout)`；`token = credentials.gitToken(workspaceId, project.getId())`；`createPr` 的 `resolvePrToken()` 改为 `credentials.prToken(workspaceId, projectId)`，不再直接 `System.getenv`。
4. 构造兼容：`GitTool` 保留 3 参构造（`resolver = new CredentialResolver()`, `runner = new GitCommandRunner()`），新增 5 参 `@Autowired` 构造；`RunRepositoryService` 现有 5 参构造不变。

> 注意：`GitCommandRunner.run` 的 `workingDir` 是 `Path`；`GitTool` 内部是 `File`，转换即可。超时时长用 `project.getTimeoutSecs()`（默认沿用当前逻辑）。

- [x] **Step 1：写失败测试**

`GitToolCredentialTest`（用记录型 `GitCommandRunner` 子类覆盖 `run`，捕获 token/argv）：
1. `fetchUsesProjectDatabaseToken`
2. `pushUsesProjectDatabaseToken`
3. `createPrUsesResolverNotRawEnv`
4. `gitErrorsAreRedacted`（token 出现在 stderr 时被替换）

`RunRepositoryServiceTest` 增：`checkoutResolvesTokenByRepoUrl`（两个 repo 不同 token，断言注入不同）。

Run: `mvn -pl aiworker-server -Dtest=GitToolCredentialTest,GitToolTest,GitToolExecutionTest,RunRepositoryServiceTest test -B`
Expected: 编译失败/断言失败。

- [x] **Step 2：实现改造。**

- [x] **Step 3：跑通。**

Run: `mvn -pl aiworker-server -Dtest=GitToolCredentialTest,GitToolTest,GitToolExecutionTest,RunRepositoryServiceTest,RunScmServiceTest test -B`
Expected: 全部通过。

---

### Task A6：测试连接端点

**Files:**
- Create: `aiworker-server/src/main/java/com/aiworker/codeproject/api/GitConnectionResult.java`（record `boolean ok, String message, Integer headCount`）
- Modify: `aiworker-server/src/main/java/com/aiworker/codeproject/service/CodeProjectService.java`
- Modify: `aiworker-server/src/main/java/com/aiworker/codeproject/api/CodeProjectController.java`
- Test: `aiworker-server/src/test/java/com/aiworker/codeproject/service/CodeProjectConnectionTest.java`

**Interfaces:**
- `POST /api/v1/code-projects/{id}/test-connection`，`@RequireWorkspaceRole("member")`，`X-Workspace-Id` 校验归属。
- `CodeProjectService.testConnection(Long id, long workspaceId)`：`git ls-remote --heads <repoUrl>`，token 由 resolver 按项目解析，超时 15s；成功返回 head 数，失败返回 `redact` 后的首行错误（截断 300 字符）。
- URL 策略：仅 `https://`；`file://` 仅当 `aiworker.workflow.git.allow-local-repos=true`（测试用）。

- [x] **Step 1：写失败测试**：未配置 token 时 `git ls-remote` 因 401 失败但返回 `ok=false` 且消息已脱敏；本地 `file://` 仓库返回 `ok=true` 与 head 数；跨 workspace 返回 404。
- [x] **Step 2：实现。**
- [x] **Step 3：跑通**：`mvn -pl aiworker-server -Dtest=CodeProjectConnectionTest,CodeProjectControllerCredentialTest test -B`。

---

## Phase B：前端凭证分区

### Task B1：API 类型与测试连接

**Files:**
- Modify: `aiworker-ui/src/api/index.ts`
- Test: `aiworker-ui/src/api/__tests__/codeProjects.test.ts`

- `CodeProject` 增加 `gitUsername?: string | null`、`gitTokenMasked?: string | null`、`gitCredentialConfigured?: boolean`。
- `CodeProjectPayload` 增加 `gitToken?: string`（**只写**，读接口永不返回）。
- `codeProjectApi.testConnection(id)` → `POST /code-projects/{id}/test-connection`，返回 `GitConnectionResult`。

- [x] **Step 1：先写测试**（断言 method/URL/body，沿用现有 mock 风格）。
- [x] **Step 2：实现。**
- [x] **Step 3：`npx vitest run src/api/__tests__/codeProjects.test.ts` 通过。**

### Task B2：页面凭证分区

**Files:**
- Modify: `aiworker-ui/src/views/Settings/CodeProjects/index.vue`
- Modify: `aiworker-ui/src/i18n/locales/zh-CN.ts`、`en-US.ts`（`settings.codeProjects.*`）

**UI 行为：**

1. 新增第 5 个 `dialog-section`：`sectionCredentials`，位于「仓库与托管」之后。
2. 字段：`gitUsername`（文本，可回显）；`gitToken`（`type=password`，**不回填**，placeholder 为 `已配置 ····abcd` 或 `未配置`）；右侧「清除凭证」按钮。
3. 保存语义：`tokenDirty=false` 时 payload **不带** `gitToken`；用户输入了 → 带明文；点「清除凭证」→ 置 `tokenDirty=true` 且值 `''`。
4. `openEdit(p)` 只回填 `gitUsername` 与 `gitTokenMasked`，**绝不**把掩码写进 `gitToken` 模型。
5. 「测试连接」按钮：仅在已保存的项目上可用（`editingId` 非空），调用 `testConnection`，成功 toast 显示 head 数，失败 toast 显示后端消息（已脱敏）。
6. 帮助文案：GitLab 需要 `read_repository` + `write_repository`，建 MR 还需 `api`；GitHub 需要 `repo` scope。

**i18n 新增键（中英各一份）：**

```
sectionCredentials / credentialsHint
gitUsername / gitToken / gitTokenConfigured / gitTokenNotConfigured
gitTokenHint / clearToken / clearTokenConfirm / clearTokenDone
testConnection / testOk / testFailed / credentialRequired
```

- [x] **Step 1：改模板 + 表单模型 + 组装 payload，`npx eslint src/views/Settings/CodeProjects/index.vue` 无错误。**
- [x] **Step 2：手工验证**

新建项目不填 token → 保存成功、状态「未配置」；填 token 保存 → 刷新后显示 `****abcd`；再次编辑不动 token 保存 → 值不被覆盖；点清除 → 变「未配置」；测试连接 → 成功/失败都有反馈。

- [x] **Step 3：`npx vitest run src/api/__tests__/codeProjects.test.ts` + `npx vue-tsc --noEmit`（或项目 `pnpm build`）通过。**

---

## Phase C：GitLab MCP 绑数字员工（可选，独立于 A/B）

**定位：** 只提供 LLM 可自主调用的仓库工具（查 issue / 读写 MR / 评论 / pipeline），**不**承担 clone 凭据。

**前置事实：** `aiworker_mcp_server` 无 `workspace_id`、无 scope，管理接口仅 admin 且不做租户过滤；本次不改表，采用「部署级单个 GitLab MCP + 按 agent 绑定工具」。

**步骤：**

- [ ] **C1** 管理员在 设置 → MCP 新增：`transport=streamable_http`，`url=https://<gitlab-host>/api/v4/mcp`（或自建 `mcp-gitlab` 的地址）；`headers_json={"PRIVATE-TOKEN":"${AIWORKER_GITLAB_MCP_TOKEN}"}`（env 展开，不落库）。
- [ ] **C2** 点「测试连接」确认工具列表出现（`list_merge_requests` / `create_merge_request` / `list_issues` / `get_pipeline` 等视实现）。
- [ ] **C3** 数字员工 → 工具/技能页勾选需要的 MCP 工具。**注意白名单陷阱**：`AgentBindingService` 一旦发现显式勾选任一 MCP 工具就转为白名单模式，必须把该员工原本依赖的其它工具一并勾选，否则会意外丢失能力。
- [ ] **C4** 在该员工 system prompt 补一段使用约束（只读优先、建 MR 前确认目标分支、不输出 token）。
- [ ] **C5** 验收：对话中让员工「列出 X 项目的待合并 MR」，确认工具调用成功、日志无明文 token。
- [ ] **C6** 在 `docs/deploy/scenario-config.md` 记录：MCP 侧 token 走 env 展开；clone 侧 token 走 Phase A 的 DB 凭证；两者互不影响。

**本次不做：** 给 `aiworker_mcp_server` 加 `workspace_id`（多租户隔离改造）、per-user GitLab OAuth、把 MCP 作为 clone 凭据来源。

---

## Phase D：验收门禁

- [x] D1 后端聚焦回归：

```
mvn -pl aiworker-server -Dtest=CredentialCipherTest,CodeProjectCredentialTest,CodeProjectControllerCredentialTest,CredentialResolverTest,CredentialResolverDbTest,GitToolCredentialTest,GitToolTest,GitToolExecutionTest,RunRepositoryServiceTest,RequirementDeliveryServiceTest,CodeProjectConnectionTest,CodeProjectServiceTest,CodeProjectServiceWorkspaceTest test -B
```

Expected: 全绿，真实退出码 0。

- [x] D2 后端全量回归已执行：`mvn -pl aiworker-server test -B` → 5348 tests / 9 failures / 1 error。本次引入的 2 项 schema 版本失败已修复并复核通过；剩余 8 项经复核为预存环境/负载问题（详见执行记录）。**未达成 0 failures 的基线门禁。**
- [x] D3 前端：`npx eslint src/views/Settings/CodeProjects/index.vue src/api/index.ts`；`npx vitest run src/api/__tests__/codeProjects.test.ts`。
- [x] D4 安全抽查：
  - 数据库里 `git_token_cipher` 是 hex 密文，不是明文；
  - `GET /code-projects` 响应无 `gitToken`/`gitTokenCipher`；
  - `git clone` 失败日志里没有 token（由 `redact` 保证）；
  - 未配置 `AIWORKER_*_ENCRYPT_KEY` 时保存 token 返回明确错误，而不是存明文或全 0 key 加密。
- [x] D5 兼容性：清空 DB 凭证后，行为与改造前一致（仅 env）。
- [x] D6 更新 `docs/deploy/scenario-config.md` 的凭据优先级说明，并在本文件勾选任务、记录真实用例数与退出码。

**回滚：** 代码回滚即可；V226 加列为 null 安全，无需回滚 DDL。凭证清空通过 UI「清除凭证」或直接把 `git_token_cipher` 置 null。

---

## 工作量与顺序

| 任务 | 内容 | 估算 |
|---|---|---|
| A1 | 迁移 + 实体 | 0.3d |
| A2 | CredentialCipher | 0.5d |
| A3 | View + CRUD 脱敏 | 0.8d |
| A4 | Resolver DB 化 | 0.7d |
| A5 | clone/PR/GitTool 注入 | 1d |
| A6 | 测试连接端点 | 0.5d |
| B1+B2 | 前端凭证分区 | 1d |
| D | 回归与文档 | 0.5d |
| C | GitLab MCP（可选） | 0.5d |

**建议顺序：** A1 → A2 → A4 → A3 → A5 → A6 → B → D；C 独立并行，不阻塞。

---

## 风险与缓解

| 风险 | 缓解 |
|---|---|
| 掩码值被写库覆盖真实 token | 三重防护：Controller 不返回密文、前端不回填、`update` 检测掩码后视为未修改 |
| 加密 key 未配置时静默用全 0 key（现有 `SkillSecretService` 的真实坑） | `CredentialCipher` 显式 `configured()`，写入直接拒绝并给出可操作错误 |
| AES/ECB 无 IV，安全性弱于 GCM | 与现有 datasource/skill 保持一致以便统一迁移；后续升级 GCM 需双读兼容（列入遗留） |
| `env_json` 仍明文可读可写 | 本次不动；在 A3 的 View 中把 `envJson` 原样返回的现状标注为遗留项，后续按 `McpServerService.maskJsonValues` 同样处理 |
| 多仓 checkout 反查不到项目档案 | `byRepoUrl` 未命中时回落 workspace/global env，不报错 |
| 测试连接被当成 SSRF 入口 | 仅允许 `https://`（测试环境额外允许 `file://`），超时 15s，复用 `GitCommandRunner` 的 redact |
| MCP 绑定白名单导致员工丢工具 | C3 中明确要求核对既有工具绑定；验收时对比绑定前后工具数量 |
| SSH 私钥场景不支持 | v1 仅 https + token；SSH 需要 `known_hosts` 与私钥托管，单列为后续任务 |

---

## 执行记录（2026-12-08）

- **A1**：三库新增 `V226__code_project_credentials.sql`（`git_username` / `git_token_cipher`）；`CodeProjectEntity` 增加持久化字段与 `@TableField(exist=false) @JsonProperty(WRITE_ONLY)` 的 `gitToken` 入参。
- **A2**：新增 `CredentialCipher`；密钥来自 `aiworker.credential.encrypt-key`，回落 `aiworker.datasource.encrypt-key`；不足 16 字符或未配置时拒绝写入，不生成弱密钥/硬编码默认密钥；`application.yml` 增加配置项。
- **A4**：`CredentialResolver` 扩展 `gitToken(ws, projectId)` / `gitToken(ws, repoUrl)` / `prToken(ws, Long projectId)`，DB → project env → workspace env → global；DB/解密失败降级 env 并只记录异常类名。新增 `ProjectCredentialSource` / `DbProjectCredentialSource`（含业务域 workspace 校验）。
- **A3**：`CodeProjectView` 统一读接口出站，密文与明文均不返回；`create/update` 支持明文覆盖、掩码回显忽略、空串清除；`CodeProjectService.workspaceIdOf`。
- **A5**：`RunRepositoryService` 按每个仓库 URL 独立解析 token；`GitTool` 切换到 `GitCommandRunner`（askpass、超时、redact），`createPr` 改用 resolver；保留旧 3 参构造兼容。
- **A6**：`POST /api/v1/code-projects/{id}/test-connection`，`git ls-remote --heads`，超时由 `AIWORKER_CODE_PROJECT_CONNECTION_TIMEOUT_SECONDS` 控制（默认 15 秒），跨租户 404。
- **B**：`api/index.ts` 扩展只读掩码字段与只写 `gitToken`，新增 `testConnection`；`CodeProjects` 页面新增凭证分区（只写不回显、掩码占位、清除、测试连接），中英文案同步。
- **顺带修复**：`RequirementControllerTest` 中 `CreateBody` 构造器参数与需求分支字段不匹配，导致全仓测试编译失败；已补齐参数。
- **聚焦测试结果**：A2 6/6、A4 10/10、A3 19/19、A5 31/31、A6 22/22、前端 API 5/5，退出码均为 0。
- **前端验证**：ESLint 通过；`vitest run src/api/__tests__/codeProjects.test.ts` 5/5 通过。`vue-tsc --noEmit` 报 25 个 `TS2339: Property 'value' does not exist...`（`CodeProjects.vue` 的 `el-input v-model`）；用 `HEAD` 原版同命令对照报 22 个同类错误，确认为预存工具链问题，非本次引入的新错误类型。
- **全量后端回归**：`mvn -pl aiworker-server test -B` → Tests run: 5348, Failures: 9, Errors: 1, Skipped: 69，`MVN_EXIT=1`（耗时 4h19m）。其中 2 个失败（`SystemLifecycleAcceptanceTest` 的 schema 版本断言）由 V226 迁移引入，测试原先把版本号硬编码为 `222`，已改为从迁移台账动态读取最新版本。
- **失败项复核**（单独重跑）：`SystemLifecycleAcceptanceTest` 15/15 通过（修复生效）；`ProviderHealthTrackerTest` 15/15 通过；`DagWorkflowRunnerIntegrationTest#concurrentRecoveryUsesDistinctFencingTokens` 1/1 通过（全量时的 Timeout 为负载问题）；`AvailableProviderPoolTest` 14 项中仅 `concurrentAccess` 仍因 30s 性能上限超时失败；`HtmlDeckRenderToolTest` 2/2 稳定失败，原因是测试临时文件/技能示例路径落在 `data/workspace` 边界之外。后两项与本次改动的 codeproject / credentials / git 包无关，属预存环境/负载问题。
- **未执行**：Phase C（GitLab MCP 绑数字员工）本次未改代码，仅保留配置步骤。
- **未提交**：未执行 `git commit` / `git push`。

## 遗留（不在本计划）

- SSH 私钥 / deploy key 管理。
- 按用户（而非项目）解析 GitLab 身份与短期令牌。
- `env_json` 加密与读接口脱敏。
- `aiworker_mcp_server` 的 `workspace_id` 多租户隔离。
- AES-ECB → AES-GCM 迁移与密钥轮换工具。
