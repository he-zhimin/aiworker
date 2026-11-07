# AI Coding 全链路研发平台 · 落地实施文档

> 日期: 2026-08-27　性质: 可执行实施文档（配合《差距分析与实施计划》使用）
> 试点域: **SRM**（仓库 `D:\repos\srm`，三仓 dev 分支，GitLab `10.1.3.232`）
> **执行方式**：按里程碑顺序执行，每个 Work Package（WP）有独立验收门（Gate）。**任一 WP 验收失败 → 回退到上一 WP 再评估，不得带病进下一阶段。**
> **代码基线**：`aiworker-server`（Spring Boot 3.5 / Java 21）、前端 `aiworker-ui`（Vue 3）。包根 `com.aiworker`。
> **TDD 铁律**：所有 Java 组件随测随写；`mvn -pl aiworker-server test` 最小复跑，绿了再 commit。

---

## 0. 如何执行本文档

1. **顺序执行**：M0 → M1 → M2 → M3 → M4 → M5 → M6。每个 WP 内部的 Task 顺序执行。
2. **每 Task 的验收**：执行「验证」小节命令，拿到预期输出才标记完成（勾选 `- [ ]`）。
3. **提交纪律**：每个 Task 完成后 `git add <本任务文件> && git commit -m "feat(ai-coding): <task>"`，不要跨 Task 混提。
4. **回滚纪律**：DB 迁移按版本顺序，Flyway 只增不删；回退 = 下一个迁移里撤销字段使用，不删前任。
5. **本机后端启停**：
   ```bash
   # 启动（JDK21 已就绪）
   "D:\Software Install Package\Java\jdk-21\bin\java.exe" -jar aiworker-server/target/aiworker-server-2.1.0-SNAPSHOT.jar --spring.profiles.active=dev
   # 重新打包（必须带 clean，否则 target 里的旧 class 会让增量编译跳过、编译报错）
   mvn -q -DskipTests -pl aiworker-server -am clean package
   ```
   > 启停统一用 `scripts\start.bat`（可加 `build` 参数先打包）和 `scripts\stop.bat`。stop.bat 只按 PID 文件 / 监听端口 / 命令行精确结束本项目进程，不会按进程名杀光所有 java。

---

## 1. 目标范围与工作分解

| 蓝图阶段 | 支撑工作流（Work Stream） | 完成定义（DoD） |
|---|---|---|
| P1 需求提交 | WS5 摄取 | 支持文字/附件/截图入需求实体，初始态【待AI梳理】 |
| P2 梳理 | WS3 员工+KB | SRM-需求梳理员工可从 SRM 代码 KB+需求 KB 检索并产出结构化需求页面 |
| P3 产品审 | WS3 状态机+审批 | 产品审通过/驳回/修改，状态正确流转 |
| P4 方案 | WS3 | SRM-方案设计员工产出方案页面 |
| P5 联合评审 | **WS2 会签** | 产品+技术双票、全票通过才放行 |
| P6 编码 | **WS1 编码能力** + WS4 | 编码员工在 `req-<id>` 分支真实改 SRM 代码并出 PR |
| P7 双层评审 | WS4 | AI 评审报告 + 研发放行；驳回则 AI 更新同一分支 |
| P8 测试发布 | WS4 | 编译/静态/单测报告入 PR，人工 merge + 交接单，归档 |
| 跨切面 | WS0 环境 / WS3 调度 / WS5 看板 / WS6 多域 | 成本可查、审计可追溯、流程可开关 |

研究结论（写死到文档，避免实现期反复）：
- **质量门重定义**：`单元测试全覆盖` → `编译自检 + 静态扫描 + 核心逻辑增量单测 + 人工 merge`（对 SRM Java8/MEIQI/达梦栈的唯一可行形态）。
- **Git 形态**：平台补 `git_ops` 工具（branch/status/diff/commit/push/createPr/rebase/detectConflicts），实际改码提交交给 ACP 员工（Claude Code 原生 git）。
- **发布边界**：到 PR + 人工 merge + 交接单为止，生产保持人工。

---

## 2. 先决条件与环境

### 2.1 运行时环境（AIWorker 服务器/本机）
| 项 | 要求 | 验证命令 |
|---|---|---|
| JDK 21（运行) | ✅ 已就绪 | `"D:\Software Install Package\Java\jdk-21\bin\java.exe" -version` |
| JDK 8 + Maven（编译 SRM） | 安装，本机建议 `D:\Software Install Package\Java\jdk-8u...\` + maven 3.6.x | `JDK8_HOME/java -version; mvn -v` |
| meicloud nexus 可达 | `~/.m2/settings.xml` 配好私仓（SRM 代码依赖 mideacloud-parent 与 sdk-std JAR） | 在 `D:\repos\srm\sdk-project-impl-extend` 下 `mvn -o -q compile -pl sdk-project-base-impl`（首次需联网拉依赖） |
| ACP claude-code 端点 enabled | 数据库 `aiworker_acp_endpoint.enabled=1`（id 9100002），环境修复已完成 | 控制台 Test → OK |
| GitLab token | 环境变量 `AIWORKER_GITLAB_TOKEN`（SRM 项目 maintainer 级 PAT） | `curl -H "PRIVATE-TOKEN:$AIWORKER_GITLAB_TOKEN" "$GITLAB_URL/api/v4/user"` |

### 2.2 SRM 工作区现状核对
- `D:\repos\srm` 三仓都在 **dev** 分支；平台内 SRM 工作区 basePath=`D:\repos\srm`。
- `aiworker_business_domain` 中 SRM 行：`code_kb_id`/`requirement_kb_id` 已指向 SRM-代码资产/需求 KB；`git_repo_url` 需补成 `http://10.1.3.232/srm/srm2.0/sdk-project-impl-extend.git`（编码主仓）。
- **核对命令**（本机）：
  ```bash
  curl -s http://localhost:18088/api/v1/business-domains -H "Authorization: Bearer $TOKEN"
  ```

### 2.3 决策记录（已按建议拍板，实施期不得返工）
| # | 决策 | 结论 |
|---|---|---|
| D1 | Git 形态 | 平台做 `git_ops` 原子动作；改码提交归 ACP 员工 |
| D2 | 测试环境 | AIWorker 侧装 JDK8+Maven 跑编译；单测增量 |
| D3 | 发布边界 | PR+人工 merge+交接单 |
| D4 | 质量门定义 | 见 §1 |
| D5 | 代码索引 | MVP 维持 MEMORY+read_file+wiki；M5 再评估向量索引 |
| D6 | 会签实现 | 新增 `group_approval` step mode（含法定人数+投/票存根），不串双节点 |
| D7 | 原型摄入 | MVP 落库为附件+描述，原型解析后置 |

### 2.4 新增 DB 表/列速览（§5 有完整 DDL）
`V182` agent.business_domain_id · `V183` aiworker_requirement + aiworker_conversation.requirement_id + aiworker_requirement_artifact · `V184` aiworker_workflow_run_pause 会签列 · `V185` aiworker_business_domain.git_project_id/settings_json + aiworker_requirement_cost · `V186` aiworker_requirement_review

---

## 3. 架构总览（新增组件）

```
浏览器/业务方 ──→ RequirementController ──→ aiworker_requirement(状态机)
                                               │ 提交
                                               ▼
                                    DomainScheduler(@Scheduled 30s, 域并发槽)
                                               │ 取一个【排队/重试】需求
                                               ▼
                                    startRequirementRun(): 建/reuse conversation →
                                    WorkflowRunner.run(需求→交付 workflow, inputs={requirementId})
                                               │
                 ┌─────────────────────────────┼──────────────────────────────┐
                 ▼                             ▼                              ▼
   P2/P4 员工步骤(review 员工)      P6 编码步骤(编码员工:           P7 评审步骤(评审员工)
   await_approval/group_approval   · 调用 acp_claude-code_prompt(30min)         │
   → ApprovalResumeBridge          · 调用 git_ops(branch/commit/push/createPr) ▼
                                   └─ git_ops ──→ GitLab REST(create PR)     收盘:人工 merge 交接
                                                        │
                                        BuildTool(mvn -o compile)/静态扫描 ──→ PR 报告
```

**新组件清单**（本工程新增）：
1. `com.aiworker.requirement` — RequirementEntity/Mapper/Service/Controller/Artifact、状态机
2. `com.aiworker.requirement.scheduler.DomainScheduler` — 域并发调度
3. `com.aiworker.requirement.cost` — CostLedger 聚合 + 看板 API
4. `com.aiworker.tool.builtin.GitTool` — git_ops
5. `com.aiworker.tool.builtin.BuildTool` — 编译/静态扫描
6. `com.aiworker.acp.client.AcpSessionRegistry` — ACP 会话复用
7. `com.aiworker.workflow.runtime.mode.GroupApprovalStepAdapter` + parser/validator 支持 + `GroupApprovalVoteController`
8. `com.aiworker.audit.support` — resourceType 常量扩展
9. resources/domain-templates/{srm,tms,wms}/ — 4×4 提示词模板
10. `com.aiworker.domain.provision` 增强（记忆文档 seed + business_domain_id + git 配置）

---

## 4. 里程碑 M0 —— 基线整理 + 环境就绪

### WP0.1 提交领域底座代码
- [ ] **0.1.1** 提交 `com/aiworker/domain/**` + `V181__business_domain.sql`（当前未提交）：
  ```bash
  git add aiworker-server/src/main/java/com/aiworker/domain aiworker-server/src/main/resources/db/migration/{h2,mysql,kingbase}/V181__business_domain.sql
  git commit -m "feat(ai-coding): business domain provisioning (workspace+KB+agents+row)"
  ```
- [ ] **0.1.2** 补 `BusinessDomainServiceTest`（`aiworker-server/src/test/java/com/aiworker/domain/BusinessDomainServiceTest.java`），覆盖：`findBySlug` 幂等（重复 provision 抛 `aiworkerException`）、`provision` 后 domain 行 + workspace + 2 KB + 4 agent 存在。
  > 测试用 H2 test profile + 内存 H2；若 `BusinessDomainSeeder` 干扰，测试类 `@DirtiesContext` 或排除 Seeder（`@MockBean BusinessDomainSeeder`）。
- [ ] 验证：`cd aiworker-server && mvn -q test -Dtest=BusinessDomainServiceTest` → BUILD SUCCESS。

### WP0.2 打样需求（今晚可做，全计划的"钥匙"）
- [ ] **0.2.1** 在 `D:\repos\srm` 用存量需求打样：`sdk-project-impl-extend/req/20260331_月台新增字段.md`（月台新增字段）。
- [ ] **0.2.2** 用流式接口让 SRM-AI编码员工（agentId 见 §5.2「SRM-员工台账」）执行：读需求→读存量代码（`D:\repos\srm`）→在 `req-20260827-dock` 分支新增/改字段并本地 `git commit`（**不 push**）：
  ```bash
  curl -N -s "http://localhost:18088/api/v1/agents/{SRM编码agentId}/chat/stream?message=<编码指令>&conversationId=req-20260827-dock" \
    -H "Authorization: Bearer $TOKEN" -H "X-Workspace-Id: 1"
  ```
  编码指令模板（put into a utf-8 file 再 `--data-binary`，避免 Win Bash 中文乱码）：
  ```text
  需求：sdk-project-impl-extend/req/20260331_月台新增字段.md。
  第一步读取该需求与 sdk-project-entity 中月台相关实体；第二步按 SRM Ext 扩展风格（Ext* 类/BaseResult/BaseEntity/MyBatis-Plus 注解）实现后端字段扩展，含必要注释；
  第三步在 req-20260827-dock 分支提交（仅本地 commit，不 push）。
  输出：改动文件清单 + 关键 diff 摘要。
  ```
- [ ] **0.2.3 记录 4 项指标**（写入 `docs/_编码打样记录.md`）：①是否产出可编译 diff；②单次 ACP 调用的耗时；③是否触发 5min 超时（工具级超时当前 300s，若触发→M1 必修）；④是否需要人工干预轮次。
- [ ] **Gate 0**：若 ②>4min 或 ③触发，则 **M1 编码能力为最高优先**；若②<4min 且 diff 可用，仍按序做 M1 但可放慢。

### WP0.3 快照编译环境
- [ ] **0.3.1** 安装 JDK8 + Maven 3.6；配置 `~/.m2/settings.xml`（mirror 指向 meicloud nexus）。
- [ ] **0.3.2** 验证 `sdk-project-base-impl` 可编译：`cd D:\repos\srm\sdk-project-impl-extend && mvn -q compile -pl sdk-project-base-impl` → BUILD SUCCESS。
- [ ] **0.3.3** 配置 `application.yml`（或 application-dev）：
  ```yaml
  aiworker:
    agent:
      tool:
        timeout:
          default-timeout-seconds: 300
          per-tool:
            acp_claude-code_prompt: 1800    # 编码员工的 ACP 工具给 30 分钟
  ai-coding:
    srm:
      gitlab-url: http://10.1.3.232
      build:
        mvn-home: <Maven3.6-HOME>
        jdk8-home: <JDK8-HOME>
        repo-dir: D:/repos/srm
  ```
  （新配置类 `AicodingProperties`，`@ConfigurationProperties(prefix="ai-coding")`，M1 创建，0.3.3 只留 placeholder。）

---

## 5. 里程碑 M1 —— 编码能力（ACP 会话复用 + 流式 + Git/PR）

> 目标：编码员工能对 SRM 真实仓库完成"改码 → 提交 → 出 PR"，时长可达 30 分钟级，且过程可流式查看、可取消。这是全闭环的地基。

### WP1.1 配置类与骨架
- [ ] **1.1.1 新建** `aiworker-server/.../config/AicodingProperties.java`
  ```java
  @ConfigurationProperties(prefix = "ai-coding")
  @Component
  public record AicodingProperties(
      Srm srm) {
    public record Srm(String gitlabUrl, String baseBranch,
                      Mvn mvn, String repoDir,
                      String projectId,       // GitLab project numeric id
                      long buildToolTimeoutSecs) {
      public record Mvn(String home, String jdk8Home) {}
    }
  }
  ```
- [ ] **1.1.2 新建** `com/aiworker/acp/client/AcpSessionRegistry.java`（会话复用核心）
  ```java
  @Component
  @RequiredArgsConstructor
  public class AcpSessionRegistry implements AutoCloseable {
      public record SessionHandle(String key, Long endpointId, AcpStdioClient client,
                                  String sessionId, String cwd,
                                  AtomicBoolean inFlight) {}
      private final Map<String, SessionHandle> sessions = new ConcurrentHashMap<>();
      private final ObjectMapper objectMapper;
      private final AcpEndpointService endpointService;
      private final AcpRuntimeSupport runtimeSupport;

      public synchronized SessionHandle getOrCreate(String endpointName, String cwdHint,
                                                    KeyBuilder keyBuilder) {
          // key = keyBuilder.apply(endpointName, resolvedCwd)
          // 命中且 !inFlight → 返回；否则销毁旧的，重新 spawn+initialize+session/new；
          // spawn 复用 AcpDelegationService.spawnEndpoint(...)（下述）
      }
      public AcpStdioClient client(String key) { ... }
      public void markBusy(String key); public void markIdle(String key);
      public void terminate(String key);   // session/terminate + client.close() + remove
      public void terminateAll();
      @PreDestroy void shutdown() { terminateAll(); }
  }
  ```
  `KeyBuilder = (endpoint, cwd) -> endpoint + "@" + cwd`。

### WP1.2 AcpDelegationService 异步化 + 流式
- [ ] **1.2.1 重构** `AcpDelegationService`（保留 `prompt(endpointName,userPrompt,cwdHint)` 作为聚合便捷入口，内部走新路径）：
  - 抽出 `spawnEndpoint(endpointName, cwdHint)` → `SessionHandle`（现 100-122 行逻辑移入）。
  - 新增 `String promptOnSession(String endpointName, String userPrompt, String cwdHint, long timeoutMs, Consumer<String> chunkSink)`：
    ```java
    var handle = sessionRegistry.getOrCreate(endpointName, cwdHint, AcpSessionRegistry::defaultKey);
    handle.inFlight().set(true);
    try {
        sessionRegistry.markBusy(handle.key());
        var buf = new StringBuilder();
        // 每次 session/prompt 前重置 buf；notification handler 既 append 又透传 sink
        handle.client().setNotificationHandler(notif -> {
            // 复用现 wireHandlers 里的 agent_message_chunk 解析 extractText
            // 在 append(buf) 的同时 if (chunkSink != null) chunkSink.accept(text);
        });
        var params = objectMapper.createObjectNode();
        params.put("sessionId", handle.sessionId());
        params.put("prompt", buildPromptArray(userPrompt));
        var resp = handle.client().sendRequest("session/prompt", params, timeoutMs);
        return buf.toString().trim();
    } finally { handle.inFlight().set(false); sessionRegistry.markIdle(handle.key()); }
    ```
  - `promptOnSession` 的 timeout：由 `AicodingProperties.srm().buildToolTimeoutSecs()`… 不对，用新配置 `ai-coding.acp-delegation-timeout-secs`（默认 1800）。加进 `AicodingProperties`。
  - **取消**：`AcpStdioClient` 增加
    ```java
    private final ConcurrentHashMap<Long, CompletableFuture<JsonNode>> inFlight = new ConcurrentHashMap<>();
    public void cancelRequest(Long id) { var f = pending.get(id); if (f!=null) f.cancel(true); }
    ```
    并在 `sendRequest` 记录 `inFlight.put(id,future)`，完成时移除。`AcpSessionRegistry.cancel(key)` 调用之。
- [ ] **1.2.2 包装工具注入会话上下文**：`AcpSkillBridge.registerWrappers`（271 行）与 `AcpSkillWrapperToolFactory`（95 行）两个回调改为 `(userPrompt, cwdHint, ToolContext ctx) ->`，从 `ToolExecutionContext.conversationId()` 取 conversationId 传给 `promptOnSession(..., chunk -> { if (conversationId != null) streamTracker... })`。流式转发：
  ```java
  // 注入 StreamTracker（工具执行器已持有）：
  // 在 ToolExecutionExecutor.executeSingleTool 内调用本工具前，已设置 ThreadLocal conversationId；
  // chunkSink 实现里经 @Component ChatStreamTracker.broadcastObject(conversationId, "acp_chunk", {"text": chunk}, true)
  ```
- [ ] **1.2.3 工具超时配置生效**：确认 `aiworker.agent.tool.timeout.per-tool["acp_claude-code_prompt"]`、`acp_claude-code_*`（skill 名）被 `getToolTimeoutMs` 读到时值 1800（配置 job 见 WP1.0 / 0.3.3）。
- [ ] **1.2.4 生命周期**：`AcpSessionRegistry.shutdown()` 注册 `@PreDestroy`；编码 workflow 结束（包括失败/取消）由调度器调用 `terminate(key)`，防止进程泄漏。
- [ ] **验证**：
  ```bash
  cd aiworker-server && mvn -q -DskipTests package
  # 重启后，用打样指令（WP0.2.2，去掉 local commit 限制，改 push+createPr）跑一次
  ```
  预期：SSE 里能看到 `acp_chunk` 事件；超过 5 分钟不再报错（观察日志 "ACP request timed out" 不再出现）；结束后 spawned java 子进程数回落（`tasklist | findstr claude` 或 jps）。

### WP1.3 GitTool（git_ops 工具）
- [ ] **1.3.1 新建** `com/aiworker/tool/builtin/GitTool.java`（`@Tool(name="git_ops")`；复用现有 ShellExecute 的守卫/审批管线但独立实现，避免耦合 Execute 60s 上限）：
  - 动作与参数（tool schema 为 action 枚举 + 参数）：
    | action | 参数 | 说明 |
    |---|---|---|
    | `createBranch` | `branch` | 基于 baseBranch 新建分支（幂等：已存在则 checkout） |
    | `status` / `diff` | `path?` | 工作区状态/差异 |
    | `commit` | `message` | `git add -A && git commit`（approval 默认关闭，写操作走工具守卫） |
    | `push` | `branch` | push 到 origin（需 token/凭据） |
    | `createPr` | `sourceBranch,title,description` | GitLab REST（见下） |
    | `rebase` | `fromBranch` | 将当前分支 rebase 到 fromBranch，返回冲突文件列表 |
    | `detectConflicts` | `fromBranch` | `git merge --no-commit --no-ff fromBranch` 探测，完事回滚 |
  - 仓库定位：`AicodingProperties.srm().repoDir()`（`D:/repos/srm/sdk-project-impl-extend`）。
  - **createPr 实现**（GitLab REST，`http://10.1.3.232`）：
    ```java
    var token = System.getenv("AIWORKER_GITLAB_TOKEN");
    var body = Map.of("source_branch", sourceBranch, "target_branch", baseBranch,
                      "title", title, "description", description, "remove_source_branch", true);
    // PATCH 或 POST /api/v4/projects/{projectId}/merge_requests
    // projectId 取自 AicodingProperties.srm().projectId()
    // 返回 {iid, web_url, state}
    ```
  - 凭据注入：Git 推拉用 http token 包在 URL（或 `git -c http.extraheader=PRIVATE-TOKEN:...`），**日志不得打印 token**（`GitTool` 全部日志用 `***` 掩码）。
- [ ] **1.3.2 单元测试** `GitToolTest`（本地构造临时 git 仓库，`git init` + 两次 commit）覆盖：createBranch/commit/push/local、detectConflicts 同文件改冲突返回 1 个文件、diff 摘要。createPr 用本地 MockWebServer 桩 GitLab 响应。
  > 测试在 `aiworker-server/src/test/java/com/aiworker/tool/builtin/GitToolTest.java`（TemporaryFolder + JGit 或系统 git）。
- [ ] **1.3.3 工具注册**：确认 `ToolRegistry` 自动发现（@Tool 方法即注册）；给 AI编码员工 / AI评审员工绑定 `git_ops`：`PUT /api/v1/agents/{id}/tools` body `["git_ops"]`。
- [ ] **1.3.4 守卫**：在工具守卫里给 `git_ops`（commit/push/createPr）预置 approval 规则（`manage:agents` 角色可放行；实现参照现有 ToolGuardService require_approval）。

### WP1.4 编码打样二（真实 PR）
- [ ] **1.4.1** 重复 WP0.2 打样，指令末端加"推送到 `req-20260827-dock` 分支并调用 git_ops 创建 PR（target=dev）"。
- [ ] **1.4.2** 验收（**Gate 1**）：
  1. `req-20260827-dock` 提交存在且 `git diff dev...分支` 与需求匹配；
  2. GitLab 出现 PR，描述含需求/方案链接；
  3. SSE 全程可看 chunk，无 5min 超时日志；
  4. 平台无 java/python/node 残留进程（`AcpSessionRegistry` 正常 terminate）。
  - 不达标 → 回到 WP1.2/1.3 修，不进入 M2。

---

## 6. 里程碑 M2 —— 联合评审会签（group_approval）

### WP2.1 StepMode + Parser + Validator
- [ ] **2.1.1** `workflow/compiler/ir/StepMode.java` 增加 record：
  ```java
  public record GroupApproval(String approvalKind, List<String> approverChannels,
                              List<String> approverUserIds, String approvalMessage,
                              Integer timeoutSecs, int requiredApprovals) implements StepMode {
      @Override public String typeName() { return "group_approval"; }
  }
  ```
- [ ] **2.1.2** `WorkflowParser.parseMode` 增加分支：
  ```java
  case "group_approval" -> new StepMode.GroupApproval(
      text(raw, "approvalKind", "manager"),
      list(raw, "approverChannels", List.of("web")),
      list(raw, "approverUserIds", List.of()),
      text(raw, "approvalMessage", ""),
      raw.has("timeoutSecs") ? raw.get("timeoutSecs").asInt() : null,
      raw.has("requiredApprovals") ? raw.get("requiredApprovals").asInt() : 1);
  ```
- [ ] **2.1.3** `WorkflowSchemaValidator` 为 `GroupApproval` 补校验：`requiredApprovals >= 1`，`<= approverUserIds.size()`（无 userIds 时 = approverChannels.size()）。
- [ ] **2.1.4** `WorkflowAclValidator.checkAgent` 提前返回列表加入 `GroupApproval`（不调用 agent）。

### WP2.2 运行时支撑
- [ ] **2.2.1** `V184__workflow_pause_quorum.sql`（h2/mysql/kingbase 三份）：
  ```sql
  ALTER TABLE aiworker_workflow_run_pause
      ADD COLUMN required_approvals INT DEFAULT 1,
      ADD COLUMN approver_users_json VARCHAR(512),
      ADD COLUMN votes_json TEXT;
  ```
- [ ] **2.2.2** `WorkflowRunPauseEntity` 增加 `requiredApprovals/approverUsersJson/votesJson`。
- [ ] **2.2.3** 新建 `workflow/runtime/mode/GroupApprovalStepAdapter.java`（`@Component implements StepAdapter`，**Spring 自动注册**）：
  - 复用 `AwaitApprovalStepAdapter` 的 pause 建行逻辑，额外写 `required_approvals`、`approver_users_json`；
  - 同样经 `ApprovalWorkflowService.requestWorkflowApproval(...)` 进审批收件箱（kind=`group_approval`）；
  - 返回 `StepResult.paused(pauseToken, "awaiting group approval ("+n+"/"+m+")")`。
- [ ] **2.2.4** 新建 `api/GroupApprovalVoteController.java`：
  ```java
  @PostMapping("/api/v1/workflows/runs/{runId}/vote")
  public R<Void> vote(Long runId, @RequestBody VoteReq req /* pauseToken, approverUserId, decision */)
  ```
  逻辑：读 pause（`votes_json`）→ 追加本票（username 去重）→ 更新 `votes_json` → 若 `approved票数 >= required_approvals` → `workflowResumer.resume(graph, token, APPROVED, null)`；若 `denied票数 >= total-required+1` → REJECTED。
- [ ] **2.2.5** 审批收件箱呈现：`ApprovalWorkflowService.requestWorkflowApproval` 的 workflow approval 页已支持 kind 标签，组审批显示"会签 x/y"即可（非阻塞）。
- [ ] **2.2.6 测试** `GroupApprovalStepAdapterTest`：2 名审批人、required=2，第一票后 run 仍 paused，第二票后 resume→ 下一个 step 执行；`WorkflowParserTest` 新增 group_approval JSON→IR 用例。
- [ ] **验证**：
  ```bash
  cd aiworker-server && mvn -q test -Dtest=GroupApprovalStepAdapterTest,WorkflowParserTest
  ```

### WP2.3 审计扩展
- [ ] **2.3.1** `AuditEventService` 增加常量：`RESOURCE_REQUIREMENT="REQUIREMENT"`, `RESOURCE_BUILD="BUILD"`, `RESOURCE_TEST="TEST"`, `RESOURCE_BUSINESS_DOMAIN="BUSINESS_DOMAIN"`（`resource_type` 为 VARCHAR，无枚举约束，纯常量扩展）。
- [ ] **2.3.2** Requirement 生命周期（见 M3）各状态迁移 `recordSync("UPDATE", RESOURCE_REQUIREMENT, id, title, json)`；会签投票 `recordSync("APPROVE", RESOURCE_REQUIREMENT, ...)`。

---

## 7. 里程碑 M3 —— 需求领域模型 + 调度 + 成本

### WP3.1 数据模型（`V183__requirement.sql`）
```sql
CREATE TABLE IF NOT EXISTS aiworker_requirement (
    id                    BIGINT NOT NULL PRIMARY KEY,
    domain_id             BIGINT NOT NULL,
    workspace_id          BIGINT NOT NULL,
    title                 VARCHAR(200) NOT NULL,
    description           TEXT,
    status                VARCHAR(32) NOT NULL DEFAULT 'draft',
    requester_user_id     BIGINT,
    requester_name        VARCHAR(64),
    estimated_person_days DECIMAL(8,2),
    branch_name           VARCHAR(128),
    pr_url                VARCHAR(512),
    workflow_run_id       BIGINT,
    conversation_id       VARCHAR(128),
    attachments_json      TEXT,          -- [{type,url,name}...] 截图/附件/原型图
    payload_uri           VARCHAR(512),
    kb_page_ids           VARCHAR(512),
    review_notes_json     TEXT,          -- {product:{...}, tech:{...}, code:{...}}
    cancel_reason         VARCHAR(512),
    create_time           TIMESTAMP NOT NULL,
    update_time           TIMESTAMP NOT NULL,
    deleted               INT DEFAULT 0
);
CREATE INDEX idx_req_domain_status ON aiworker_requirement (domain_id, status, deleted);
CREATE INDEX idx_req_conv ON aiworker_requirement (conversation_id);

ALTER TABLE aiworker_conversation ADD COLUMN requirement_id BIGINT;

CREATE TABLE IF NOT EXISTS aiworker_requirement_artifact (
    id BIGINT NOT NULL PRIMARY KEY,
    requirement_id BIGINT NOT NULL,
    stage VARCHAR(32) NOT NULL,        -- clarified | design | review_report | build_report | close_handoff
    content_type VARCHAR(32),          -- wiki_page | text | url | attachment
    title VARCHAR(200),
    ref_id VARCHAR(200),               -- wiki page id / pr url / file
    content TEXT,
    create_time TIMESTAMP NOT NULL
);
CREATE INDEX idx_art_req ON aiworker_requirement_artifact (requirement_id);
```
**状态机**（对应蓝图 8 态）：
`draft → submitted → analyzing → product_review → designing → design_review → queued → coding → dev_review → building → closed`
例外：`analyzing/designing/coding/building` 失败 → `failed_pending`（自动重试 1 次 → 仍失败 → 人工）；`closed` 终态；MVP 无 cancel。

### WP3.2 实体与 API
- [ ] **3.2.1** `com/aiworker/requirement/model/RequirementEntity.java`（`@TableName("aiworker_requirement")`，字段与 DDL 对齐）+ `RequirementMapper.java`。
- [ ] **3.2.2** `RequirementService`：
  - `create(userId, name, domainSlug, title, description, attachmentsJson)` → 校验 domain 存在 → 建 draft 行 → 回 `id`；
  - `submit(id)` → draft→submitted，触发 WS3 workflow（经 scheduler enqueue，见 WP3.3）；
  - `transition(id, from, to, notes, actor)` → 校验 + 迁移 + 审计 + 可选 `write_memory`/页面沉淀；
  - `fail(id, retry=true)` → 重试 1 次（dispatch_count 计数：`aiworker_requirement` 无该列 → 让 `dispatch_count` 复用：scheduler 每次取号时 `UPDATE ... SET` 复用字段? 不新加列，用 `review_notes_json.retryCount`）→ `failed_pending`；
  - `reopenFailed(id)` 人工重排。
- [ ] **3.2.3** `RequirementController`（`@RequestMapping("/api/v1/requirements")`，`X-Workspace-Id`）：
  `POST /`(create, member+)、`POST /{id}/submit`、`GET /?domain=&status=`、`GET /{id}`、`POST /{id}/review`(approve/reject)、`POST /{id}/artifacts`。
- [ ] **3.2.4 数据面板查询**：`GET /api/v1/requirements/summary` → 队列总览/审核待办/闭环数/平均周期（M5 做页面时直接用）。

### WP3.3 DomainScheduler（调度核心）
- [ ] **3.3.1** 新建 `com/aiworker/requirement/scheduler/DomainScheduler.java`：
  ```java
  @Component
  @RequiredArgsConstructor
  public class DomainScheduler {
      private final RequirementMapper requirementMapper;
      private final BusinessDomainService domainService;
      private final WorkflowGraphLoader graphLoader;
      private final WorkflowRunner workflowRunner;
      private final AcpSessionRegistry acpSessionRegistry;
      private final AtomicInteger draining = new AtomicInteger();

      @Scheduled(fixedDelay = 30_000)
      public void tick() {
          for (var d : domainService.listAll()) {
              int slots = d.getConcurrency() == null ? 1 : d.getConcurrency();
              // 活跃运行数 = 统计 aiworker_requirement 中 status IN (coding,dev_review,building) AND domain_id=d 且剩余槽位
              // 取前 N 个 queued（status='queued'）按 create_time ASC
              List<Long> batch = mapper.selectQueued(d.getId(), slots, countActive(d.getId()));
              for (Long reqId : batch) startRun(reqId);
          }
      }

      private void startRun(Long requirementId) {
          var req = requirementMapper.selectById(requirementId);
          transition(req, "queued", "coding");   // 标记占用槽位
          // 建/reuse 专属 conversation（每次编码轮次）：conversation_id = "req-"+id+"-r"+seq
          // loader.load(workflowId) → runner.run(graph,
          //     new WorkflowRunRequest(workflowId, revId, wsId, "req:"+reqId, inputs))
          // inputs = {requirementId, title, branchName:"req-"+id, description, kbs:[codeKbId, reqKbId]}
      }
  }
  ```
  `selectQueued`: `WHERE domain_id=? AND status='queued' AND deleted=0 ORDER BY create_time ASC LIMIT ?`；活跃计数一次性 DB 聚合。
- [ ] **3.3.2 失败/重试**：workflow 结束 callback（`WorkflowCompletionEvent`）→ `RequirementWorkflowListener`：状态同步到 `building → closed` 或 `coding → failed_pending`（读 `review_notes_json.retryCount`），并 `acpSessionRegistry.terminateAll()`（本轮所有会话）。
- [ ] **3.3.3 workflow 完成后 `write_memory`/沉淀**：workflow 尾部一步 `write_memory` 把收尾纪要写入需求 conversation 的 memory（复用 `WorkflowStepMode.WriteMemory`）。

### WP3.4 provision 增强 + 员工台账
- [ ] **3.4.1 `BusinessDomainService.provision` 增强**（保持幂等）：
  1. 4 agent 创建后，`agentService.update`补 `businessDomainId = domain.id`（用 `AgentEntity.setBusinessDomainId`，V182 加列）；
  2. 按 `resources/domain-templates/srm/*.md` 写 4×4 记忆文档（见 §10 模板），scope=TEAM，`PUT .../workspace/prompt-files`（`WorkspaceFileController:114`）启用；
  3. 若 codeDir 非空 → `updateWatcherEnabled(codeKbId, true)`；
  4. 写 `aiworker_business_domain.settings_json`（V185）承载 `{gitProjectId, qualityGate:{mvn:true, sonar:false}, stages:{requirement:true,review:true,coding:true,test:true}}`。
- [ ] **3.4.2 `V182__agent_business_domain.sql`**：
  ```sql
  ALTER TABLE aiworker_agent ADD COLUMN business_domain_id BIGINT;
  CREATE INDEX idx_agent_bizdomain ON aiworker_agent (business_domain_id);
  ```
  `AgentEntity` 加字段 `businessDomainId`。
- [ ] **3.4.3 存量 SRM 域补数据**（一次性 SQL/接口）：更新 SRM 行的 `git_repo_url`、`git_project_id`、`settings_json`（按 §2.2）。

### WP3.5 成本归集与看板
- [ ] **3.5.1 `V185__requirement_cost.sql`**：
  ```sql
  CREATE TABLE IF NOT EXISTS aiworker_requirement_cost (
      id BIGINT NOT NULL PRIMARY KEY,
      requirement_id BIGINT NOT NULL,
      run_id BIGINT,
      agent_id BIGINT,
      conversation_id VARCHAR(128),
      prompt_tokens BIGINT DEFAULT 0,
      completion_tokens BIGINT DEFAULT 0,
      cache_read_tokens BIGINT DEFAULT 0,
      cache_write_tokens BIGINT DEFAULT 0,
      amount DECIMAL(12,4) DEFAULT 0,
      create_time TIMESTAMP NOT NULL
  );
  CREATE INDEX idx_cost_req ON aiworker_requirement_cost (requirement_id);
  ```
- [ ] **3.5.2 `RequirementCostAggregator`**（`@Scheduled(fixedDelay=300_000)`）：`aiworker_message(m.conversation_id JOIN aiworker_conversation c ON c.conversation_id=m.conversation_id AND c.requirement_id NOT NULL)` 求和 → upsert `aiworker_requirement_cost`（按 requirement_id+agent_id 行）。
- [ ] **3.5.3 金额折算**：`amount = tokens/1M * unitPricePerM`（域级单价），在查询面折算（不落冗余）。
- [ ] **3.5.4 看板 API**：`GET /api/v1/requirements/dashboard` 返回 `{queue, inFlight, reviews, closedTrend: [{date, count}], costByRequirement:[{id,title,estPD,tokens,amount}]}`。
- [ ] **3.5.5 前端页**（`aiworker-ui/src/views/RequirementDashboard.vue`，菜单「需求交付」）：只读表格 + 队列/待办/趋势三卡片；路由 meta `requiredCapability:'manage:agents'`；导航项注册（`useNavItems`）。
- [ ] **验证（Gate 3）**：构造 2 个需求（A、B）同域入队，`concurrency=1` → B 必须等 A 完成；A 失败自动重试 1 次后 `failed_pending`；看板数据=队列/成本正确。

---

## 8. 里程碑 M4 —— 质量门：构建 / 静态扫描 / 增量单测

### WP4.1 BuildTool
- [ ] **4.1.1 新建** `com/aiworker/tool/builtin/BuildTool.java`（`@Tool(name="build_check")`）：
  ```java
  // 动作 compile：在 repoDir 执行 [jdk8home]/bin/java -version 检查 + mvn -o compile -pl <module>
  // timeout 用 ToolTimeoutProperties 默认 300s（可扩到 900）
  // 输出: {exitCode, module, firstErrors: [前 30 行 maven 错误]}
  ```
  - 进程执行用现成 `ShellExecutor`（找 CLI 执行封装，避免手动 ProcessBuilder 权限风控；若无可复用，用 `ProcessBuilder` + 沙箱同 `ShellExecuteTool` 的校验）。
- [ ] **4.1.2 workflow 集成**：编码 PR 提交流程后、进入 `dev_review` 前，自动插入一步 `build_check`；失败 → 自动唤起编码员工修订（通过 workflow `conditional` + agent 重试回合，上限 2 次）→ 仍失败挂 `failed_pending`。
- [ ] **4.1.3 报告归档**：编译结果写 `aiworker_requirement_artifact(stage='build_report')`，并附在 PR description 尾部。
  - 工具绑定：给 SRM-AI编码员工绑定 `build_check`（`PUT /api/v1/agents/{id}/tools` body `["git_ops","build_check"]`），否则 workflow 的 code 步骤无法调用。

### WP4.2 静态扫描
- [ ] **4.2.1 MVP 轻量规则**（不依赖 Sonar 也可上）：`StaticScanTool` 对 PR diff 做正则规则集（硬编码密码/`select *`/`BaseResult` 用法/`@Resource` vs @Autowired/`public static final` 常量风格），输出 `[{rule,file,line,suggestion}]`；规则集放 `resources/ai-coding/rules/{srm-java,vue}.yaml`，可配。
- [ ] **4.2.2（可选，接入企业 SonarQube 时）**：`StaticScanTool` action=sonar：`mvn sonar:sonar -Dsonar.projectKey=... -Dsonar.host.url=... -Dsonar.token=${SONAR_TOKEN}`，输出 Quality Gate 状态。
- [ ] 验证：跑一轮对 `D:\repos\srm` 的 diff 扫描，能命中 2 条已知规则并写入 artifact。

### WP4.3 增量单测范本
- [ ] **4.3.1** 在 SRM 选 1 个无 DB 依赖的纯逻辑类（如金额/状态机相关 util），按项目惯例补 5-10 条 JUnit 测试，跑 `mvn test -pl <module>` 绿 → 作为模板沉淀到 `docs/AI-Coding-单测范本.md`。
- [ ] 明确不追覆盖率，"配套单测"= 编码员工对**新增纯逻辑方法**补测（写入编码员工 AGENTS 模板 §10）。

### WP4.4 发布交接单
- [ ] **4.4.1** 评审通过后：人工在 GitLab merge PR → 平台登记 `pr_url` 合并状态 → 生成交接单（改动文件/diff 摘要/回滚点=merge 前 commit SHA/验收截图/静态+编译报告链接）存 `aiworker_requirement_artifact(stage='close_handoff')` → 需求置 `closed`。
- [ ] 验证（**Gate 4**）：从编码到 closed 全程人工点两个动作（merge + 确认），中间 AI 全自动。

---

## 9. 里程碑 M5 —— 产品化增强（按需迭代）

| WP | 内容 | 与蓝图对应 |
|---|---|---|
| 5.1 摄取 | `POST /api/v1/requirements` 支持 `attachments: [{type:'image'|'doc'|'proto', dataUrl}]`，后端用 `DocumentExtractTool` 解析 PDF/Word 生成描述并入 `attachments_json` | P1 多格式 |
| 5.2 冲突/重复识别 | 需求梳理员工 AGENTS 模板固化步骤：先检索同域需求 KB 的 `[[wikilinks]]` + 语义搜索，命中即输出"疑似重复/冲突"并 `review_notes_json`：`{conflict:[{reqId,reason}]}`；产品审核时可见 | P2 冲突识别 |
| 5.3 流程开关 | `aiworker_business_domain.settings_json` 的 `stages.*` 读入 workflow step 的 `conditional`（false 时跳过对应 agent 步骤） | C3 流程配置中心 |
| 5.4 审计聚合 | `GET /api/v1/audit/events?resourceType=REQUIREMENT` 已可用（§WP2.3 常量扩展后） | C4 可追溯 |
| 5.5 前端需求页 | `RequirementDetail.vue`：看板 + 附件预览 + 各关卡意见 + 审批收件箱（复用现有） | C2/C4 UX |

## 10. 里程碑 M6 —— 多域复制 + 运营

- [ ] 对 TMS/WMS 各执行一次 provision（SRM 已验证的模板）→ 改 `resources/domain-templates/{tms,wms}/` 域记忆文档（业务域知识）→ 配 `gitRepoUrl/projectId`。
- [ ] 运营手册要点（附录 C）：模型配额告警（token/天）、ACP 最长编码 30min、会话泄漏巡检（`AcpSessionRegistry` 指标）、需求关闭后会话清理。

---

## 11. 智能体模板资产（resources/domain-templates/srm/）

> provision 时写入 4 员工 × 4 文件。**核心资产，写死进版本库。** 以下给全 **需求梳理** 与 **AI 编码** 两份，方案/评审给出硬性要点（实现者按同一格式扩写）。

### 11.1 systemPrompt（四员工通用前缀）
```
你是 SRM 域的{{角色}}。目标：{{目标}}。背景：{{背景}}。
规则：① 输出使用中文；② 所有结论必须注明依据（文件:行号 / wiki 页 [[slug]]）；
③ 严禁编造不存在的类、接口、URL；④ 存货代码只改 Ext* / Pj* 薄层，标准代码（sdk-std-*）不可见、不可改。
```
（由 `BusinessDomainService.provision` 生成 `name+"-"+角色` 的 systemPrompt 现改为拼接此模板 + 各角色 AGENTS 里的细则。）

### 11.2 SRM-需求梳理员工
`AGENTS.md`
```markdown
# 工作准则
1. 接到原始需求先执行【资产检索】：wiki_search_pages(code KB)、wiki_semantic_search(需求 KB)，
   再 read_file 直接读 D:\repos\srm 相关源码（优先前端 ui/src/modules + 后端 sdk-project-*-impl）。
2. 产出结构化需求文档并 wiki_create_page 落到 <域>-需求 KB，slug 命名 `req-<需求编号>-<领域>`：
   - 功能描述（含业务边界、异常场景、交互规则）
   - 入参 / 出参（字段级）
   - 验收标准（可勾选）
   - 关联存量模块（文件:行号）
3. 疑似重复/冲突：检索命中历史需求时，在文档标注 `conflict:[{reqId,reason}]`，禁止吞掉。
4. 完成前自检：是否覆盖 8 状态流转？是否给出存量代码坐标？无依据字段不得出现。
```
`SOUL.md`：`诚实优先 · 存量复用优先于新造 · 业务严谨（金额/状态/权限三个放大器优先核对）· 每个结论可回源。`
`PROFILE.md`：SRM 需求梳理专家。熟悉 `D:\repos\srm` 三仓结构与 SRM 六大业务域（供应商/寻源/合同/对账/绩效/质量）。
`MEMORY.md`：存量资产索引 + 已沉淀需求清单（含对账业务流 8 状态、月台字段需求等）。

### 11.3 SRM-AI编码员工
`AGENTS.md`
```markdown
# 工作准则
1. 编码三步：① 读需求文档（requirement payload）与已确认技术方案；② 读存量代码（先 grep 相关
   Controller/Service/Entity，再 read_file 精读；前端 ui/src/modules/{buyer|supplier} 与后端
   sdk-project-<域>-impl 的 Ext* 类）；③ 再写代码。
2. 实现约束（SRM）：Java8/SpringCloud；实体 @TableName/@TableId/@TableField + BaseEntity；
   接口用 BaseResult 包装（ext 端点）；跨服务 Feign 走 cloud-biz-feign-pj；SQL 变更放
   cloud-srm-project-extend/sql/sit/<业务>/；前端 Vue2.7 + 现有 $api.xxx(前端 service/modules)。
3. 只改 Ext* / Pj*；标准代码(sdk-std-*)只读引用，不得修改。
4. 配套单元测试：仅对新增**纯逻辑方法**（工具类/状态机/金额计算）在对应模块补 JUnit，锁死输入输出。
5. 工作流纪律：每完成一个可编译步骤本地 commit（消息含需求编号）；**push 与创建 PR 必须调用
   git_ops 工具按分支策略执行**；不得绕过审批直接 push。所有源文件改动后必须自检：编译不报错。
```
`SOUL.md`：`存量复用 · 兼容优先 · 最小改动 · 注释只在意图非显然处 · 不引入新框架依赖。`
`MEMORY.md`：
```markdown
# SRM 代码结构速记
- 前端：Vue2.7；模块入口 ui/src/modules/{buyer|supplier|common}/<功能>/{api,router,views}；API 在 src/service/modules/*.js（异步路由自动发现）。
- 后端：sdk-project-entity（数据模型/DTO）+ sdk-project-<域>-impl（controller/service/repo/mapper）；
  二开在 cloud-srm-project-extend/biz/cloud-biz-pj。
- 典型新增功能落点：实体→entity/、逻辑→<域>-impl、跨服务→cloud-biz-feign-pj、SQL→sql/sit、前端→modules/{buyer|supplier}。
# 各业务域要点
- 对账：8 状态机 WAIT_PMC_CONFIRM→…→发票更新；金额精度敏感；越权与注入红线清单见评审员工 MEMORY。
```

### 11.4 SRM-方案设计员工 / SRM-代码评审员工
- 方案设计 `AGENTS.md` 硬性要点：输出模板（改动范围/DB变更/接口设计/依赖服务/兼容改造点/风险点）；先引 REQ 页；`[[wikilinks]]` 链到需求与代码页；风险必须给等级与缓解。
- 代码评审 `AGENTS.md` 六维（语法/规范/安全/性能/覆盖率/兼容）+ 红线清单（对账状态机、金额精度、越权 path、SQL 注入）+ 输出 `[{severity,file,line,reason,suggestion}]` 到 `dev_review` 关卡。

---

## 12. 需求→交付 workflow（JSON 全文，落库为 `SRM-需求交付`）

> 下划线括号为占位符，实现时替换：`<SRM代码KB-id>`、`<SRM需求KB-id>`、`<SRM-需求梳理员工 agentId>`、`<SRM-方案设计员工 agentId>`、`<SRM-AI编码员工 agentId>`、`<SRM-代码评审员工 agentId>`。步骤按需要可被 `settings_json.stages.*` 以 `conditional` 跳过。

```json
{
  "schemaVersion": "1.0",
  "inputs": [
    {"name":"requirementId","type":"json"},
    {"name":"title","type":"string"},
    {"name":"description","type":"string"},
    {"name":"branchName","type":"string"},
    {"name":"kbIds","type":"json"}
  ],
  "steps": [
    {"name":"clarify","agentId":<SRM-需求梳理员工 agentId>,
     "promptTemplate":"需求『{{ inputs.title }}』。原始描述:{{ inputs.description }}。先检索 {{ inputs.kbIds }} 两个知识库并读存量源码，输出结构化需求文档并存为 wiki 页。",
     "timeoutSecs":600,
     "mode":{"type":"sequential"},
     "outputVar":"clarifyDoc","outputContentType":"text"},
    {"name":"product_review","mode":{"type":"await_approval","approvalKind":"product","approverChannels":["web"],
     "approvalMessage":"请审核需求『{{ inputs.title }}』梳理结果：{{ outputs.clarifyDoc }}","timeoutSecs":172800},"outputVar":"productVerdict"},
    {"name":"design","agentId":<SRM-方案设计员工 agentId>,
     "promptTemplate":"基于梳理结果撰写技术方案（改动范围/DB变更/接口/依赖/兼容/风险），引用代码 KB。",
     "timeoutSecs":900,"mode":{"type":"sequential"},"outputVar":"designDoc","outputContentType":"text"},
    {"name":"joint_review","mode":{"type":"group_approval","approvalKind":"design","approverChannels":["web"],
     "approverUserIds":[<产品负责人 userId>,<技术负责人 userId>],"requiredApprovals":2,
     "approvalMessage":"联合评审技术方案：{{ outputs.designDoc }}","timeoutSecs":172800}},
    {"name":"code","agentId":<SRM-AI编码员工 agentId>,
     "promptTemplate":"在 {{ inputs.branchName }} 分支实现需求『{{ inputs.title }}』：先读梳理/方案产物，再按 AGENTS 编码三步改造 D:/repos/srm，本地 commit；完成后调用 build_check 自检，结果与改动写回。",
     "timeoutSecs":1800,"mode":{"type":"sequential"},"outputVar":"codeSummary","outputContentType":"text"},
    {"name":"code_review","agentId":<SRM-代码评审员工 agentId>,
     "promptTemplate":"评审分支 {{ inputs.branchName }} 相对 dev 的 diff（git_ops diff + 报告），输出六维意见。",
     "timeoutSecs":900,"mode":{"type":"sequential"},"outputVar":"reviewReport"},
    {"name":"code_approve","mode":{"type":"await_approval","approvalKind":"code","approverChannels":["web"],
     "approvalMessage":"研发复核评审报告并放行/驳回：{{ outputs.reviewReport }}","timeoutSecs":172800}}
  ]
}
```

**触发器**（可选 webhook）：`POST /api/v1/triggers`，pattern `webhook`, target `agent|workflow=SRM-需求交付`, payloadTemplate `映射 body→inputs`。

---

## 13. 端到端验收剧本（执行 §12 后按此走）

1. `POST /api/v1/requirements` 建需求（带一张表设计截图 attachment）。
2. 状态 `draft`；`POST /{id}/submit` → `analyzing`；业务在 web 聊天看梳理员工流式过程与产业 wiki 页。
3. 产品审核：approve → `designing`；看方案页。
4. 联合评审：产品+技术两人各投一次 → 第二票后 workflow 恢复 → `queued`（concurrency=1 时）→ `coding`。
5. 编码员工跑 `req-<id>` 分支、push、`createPr`；SSE 可见 `acp_chunk`；GitLab 出现 PR 含 build_report。
6. 评审报告 → 研发 approve →（或驳回→编码更新同一分支再审，上限 2 次）→ 人工 merge。
7. 交接单生成 → `closed`；`/api/v1/requirements/dashboard` 成本>0；`/audit/events?resourceType=REQUIREMENT` 全量可查。

---

## 14. 附录
- **A 关键既有文件索引**：`AcpDelegationService`(5min 超时:127)、`WorkflowParser.parseMode`、`StepAdapterRegistry`(自动注册)、`ToolTimeoutProperties`(aiworker.agent.tool.timeout)、`WorkspaceFileController:104/114`(prompt-files)、`TokenUsageService`、`AuditEventService`、`BusinessDomainService.provision`、`V181`。
- **B 打样指令 UTF-8 注意**：Windows Git Bash 传中文 JSON 用 `--data-binary @file` + 文件 UTF-8（记录于 SRM 域底座验证记录）。
- **C 运营检查单**：每周 ACP 会话残留巡检；月末成本对账；TMS/WMS 域按 M6 复制并回归 §13。
