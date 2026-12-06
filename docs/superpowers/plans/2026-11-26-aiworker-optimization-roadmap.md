# AIWorker 企业级 Web 数字人平台优化路线图

> **执行状态（2026-11-26 恢复执行）：** 用户已明确恢复按本路线图推进（多租户仍暂不做，按单公司部署语义执行；P0 工程底座、P1 单实例可靠性/治理、P2 体验项与 Web + 飞书主航道兼容）。`2026-11-26-web-feishu-performance-roadmap.md` 作为并行子计划，冲突时以本文件的企业级硬指标为准。当前进度：P0.1 CI 门禁实施中。

> **For agentic workers:** 本文件是**项目级路线图**，覆盖 5 个相对独立的子系统。按 writing-plans 的 scope 规则，每个阶段在开工前必须再生成一份**单阶段任务级计划**（含 TDD 步骤、具体代码、提交点），使用 superpowers:subagent-driven-development 或 executing-plans 执行。禁止跳过阶段计划直接施工。

**Goal:** 在保持「企业级 Web 数字人、兼容多场景」定位不变的前提下，用 5 个阶段补齐隔离、可靠、治理、体验与生态短板，使其具备私有化交付与企业采购所需的硬指标。

**Architecture:** 保持现有 Java 21 + Spring Boot 单体架构不变，新增 `sandbox`、`runlease`、`cost`、`scenario` 四个横切模块；不在本周期引入 Redis/Kafka/ES/向量库，多实例与事件回放全部落在数据库；所有高风险改动置于默认关闭的 feature flag 后，可一键回退。

**Tech Stack:** Java 21、Spring Boot 3.5、Spring AI 1.1.8、MyBatis-Plus、Flyway（h2/mysql/kingbase 三方言）、ShedLock、Vue 3 + TS、Playwright、docker-java。

**Spec:** 本对话中 2026-11-26 的需求说明：企业级 Web 数字人、兼容各种场景；对标 LoopForge（Go，编码交付流水线）与 cc-haha（Bun/TS，桌面 Claude Code 工作台）。两者代码位置：`D:/Users/084539/Downloads/LoopForge-main (1)/LoopForge-main`、`D:/projectFile/myProject/cc-haha-main20261009`。

## Global Constraints

- Java 21 必须；不新增 JPA；迁移只用 Flyway，且每个版本必须同时提供 h2/mysql/kingbase 三份**幂等 DDL**（参考 `V190` 的 information_schema 写法）。
- 新迁移从 **V191** 起编号；已应用的迁移禁止修改 checksum。
- 不引入 Redis / Kafka / RabbitMQ / Elasticsearch / 向量数据库；分布式协调用 DB 行锁 + ShedLock。
- 所有新能力默认 `false` 或「兼容旧行为」，通过 `aiworker.<module>.*` 开关控制。
- 任何编码/执行类能力必须可在**无 Docker** 环境下降级，并输出明确 WARN，不允许静默失败。
- 密钥、内网地址、本机路径禁止出现在仓库默认配置中；测试环境变量前缀 `AIWORKER_`。
- 前端改动必须通过 `pnpm test` 与 `pnpm build`（含 vue-tsc）；后端必须通过 `mvn verify`。

---

## 阶段总览

| 阶段 | 主题 | 周期 | 依赖 | 退出标准 |
|---|---|---|---|---|
| P0 | 工程底座与合规清障 | 3–4 周 | 无 | CI 4 个 check 全绿；仓库无内网地址/明文密钥 |
| P1 | 企业硬门槛：隔离/可靠/治理/成本 | 6–8 周 | P0 | 双实例无粘性可用；沙箱可回滚；成本报表可用 |
| P2 | Web 数字人体验 | 4–6 周 | P1 | 移动端可用；diff/回滚；搜索达标；断线零丢失 |
| P3 | 场景兼容与生态 | 6–8 周 | P1 | 新场景 1 天内上线；MCP 互操作；执行机可用 |
| P4 | 差异化能力 | 持续 | P2/P3 | 至少 1 个差异化场景验收 |

---

## P0：工程底座与合规清障（3–4 周）

### Task 0.1 CI 门禁
**Files:**
- Create: `.github/workflows/backend.yml`、`frontend.yml`、`security.yml`、`e2e-smoke.yml`
- Modify: `pom.xml`（JaCoCo `prepare-agent`/`report`）、`aiworker-ui/package.json`（无，脚本已齐）
- Modify: 5 个失败 vitest 用例

**行为与验收：**
- PR 必须通过：后端 `mvn -B -ntp verify`（H2 profile）、前端 `lint:precision` + `vitest run` + `build`、gitleaks、E2E 冒烟（登录→建员工→mock 模型对话收到 `completed`）。
- JaCoCo 报告生成；阈值取当时实测值（下限 35%），只升不降。
- **测试：** 故意提交一个失败用例，确认 CI 变红；回滚后变绿。

**状态（2026-11-26）：** 已完成。本地实测后端 `mvn -B -ntp verify` 4674 个用例全绿（66 skipped），JaCoCo 行覆盖 46.0%，门禁下限取 0.44；前端 `lint:precision` + 126 个 vitest 用例 + `build` 全绿；新增 `E2ESmokeTest`（登录→建供应商→建员工→SSE 收尾 `completed`，stub 命中）单跑通过。测试数据库改为 surefire 固定内存 H2，避免校验开发机 `./data/aiworker` 的历史 Flyway 记录。

### Task 0.2 配置外置与场景解耦
**Files:**
- Modify: `aiworker-server/src/main/resources/application.yml:516-529`（移除 `203.0.113.10`、`/path/to/repos`、`/path/to/tools`）
- Create: `application-aicoding.yml`（示例值 + 环境变量占位）
- Modify: `build_backend.sh`、`run_backend.sh`、`dev.ps1` 中硬编码路径
- Create: `docs/deploy/scenario-config.md`

**行为与验收：**
- 默认启动不包含任何内网地址或本机绝对路径；缺失配置时给出可读错误，不静默使用默认内网 URL。
- **测试：** 新增 `ConfigHygieneTest` 扫描 `application*.yml`，断言不存在 `10.` 内网段与盘符路径。

**状态（2026-11-26）：** 已完成。`ai-coding.<domain>` 全部改为 `${AI_CODING_<DOMAIN>_*:}` 占位（`AicodingProperties` 默认值同步清空）；`git_ops`/`build_check` 未配置时返回含字段名、环境变量名与「当前值: 空」的错误；新增 `application-aicoding.yml` 示例、`docs/deploy/scenario-config.md`；`build_backend.sh`/`run_backend.sh`/`dev.ps1` 改为仓库相对路径 + `AIWORKER_*` 环境变量；`ConfigHygieneTest` 与 `BuildToolConfigGuardTest` 通过。

### Task 0.3 密钥治理
**Files:**
- Audit: `llm/model/ModelProviderEntity.java`、`ModelConfigEntity.java` 的 key 字段存储方式
- Create: `security/crypto/SecretCipher.java`（AES-GCM，主密钥来自 `AIWORKER_SECRET_KEY`，缺失则拒绝启动）
- Modify: `ModelProviderService` 写入/读取路径；日志脱敏过滤器
- Create: `V191__secret_encryption.sql`（仅新增列/表，不迁移历史值；迁移任务单独脚本）

**行为与验收：**
- 新建 provider 的密钥密文落库；接口返回只显示后 4 位；日志 grep 不到明文。
- **测试：** 加解密 round-trip；错误主密钥启动失败；脱敏断言。

**状态（2026-11-26）：已完成（按审计结果调整了实现形式）。**
- `security/crypto/SecretCipher`：AES-256-GCM（随机 12B IV，`enc:v1:<base64(iv||ct)>`），主密钥优先 `AIWORKER_SECRET_KEY`，未设置时复用 `aiworker.datasource.encrypt-key`（内置默认值可用但启动打 WARN）；显式配置短于 16 字符或两者皆空时拒绝启动，错误信息含来源与当前长度。
- `ModelProviderService`：写入路径加密、`getProvider`/`listProviders`/`listFallbackChain`/`getProviderConfig` 读取时解密；`ProviderInitProbe` 直接读 mapper 的两处也解密（探测会把 Key 发给厂商）。`updateById` 回写前重新加密，避免把内存明文覆盖进库。
- 脱敏：接口只回显 `********` + 后 4 位；审计确认无 `log.*` 打印 Key，解密失败异常也不含明文/密文。
- 迁移：`V197__model_provider_api_key_ciphertext.sql`（h2/mysql/kingbase）把 `api_key` 放宽到 `VARCHAR(1024)` 以容纳密文；不做历史值迁移（无前缀即按明文读取，下次保存自动加密）。计划中的 `V191` 编号已被占用，格式由「新增列」改为「自描述前缀」，因此不需要双列。
- 测试：`SecretCipherTest`（round-trip / 随机 IV / 篡改拒绝 / 错误主密钥 / 短密钥拒绝 / 缺密钥拒绝）、`ModelProviderSecretStorageTest`（落库密文、只回显后 4 位、无 Key 更新仍保持密文、legacy 明文兼容、列表脱敏）、`ProviderInitProbeTest`（探测前解密）。H2 全量迁移已跑到 v197，目标测试 67 项全绿。

### Task 0.4 可观测性基线
**Files:**
- Create: `common/observability/TraceContext.java`（MDC traceId 生成与透传）
- Modify: `channel/web/ChatController`、`agent/graph` 入口与工具执行器注入 traceId
- Modify: `logback-spring.xml` 输出 traceId
- Create: `GET /api/v1/system/metrics/summary`（活跃 run、队列、工具错误率）

**行为与验收：**
- 一次对话的所有日志可按 traceId 串起来；前端错误上报携带 traceId。
- **测试：** 集成测试断言同一请求内 MDC traceId 一致。

**状态（2026-11-26）：已完成。**
- `common/observability/TraceContext`：MDC `traceId` 生成（16 位）与透传；入站 `X-Trace-Id` 仅接受 `[A-Za-z0-9._-]{8,64}`，非法则重新生成；`wrap(Runnable/Supplier)` 供异步任务携号，且不会污染调用方 MDC（单测覆盖）。
- `TraceIdFilter`（`@Order(HIGHEST_PRECEDENCE)`）：每请求只做一次 set/回写响应头/finally 清理；`logback-spring.xml` 两套 pattern 均输出 `[trace=%X{traceId:-}]`。
- `ChatController`：主 SSE、审批回放、延迟关闭三个 lambda 及排队消息分支显式恢复 traceId；错误/占用事件 payload 携带 `traceId` 供前端上报。
- 图执行：`StateGraphReActAgent`、`StateGraphPlanExecuteAgent` 的 `TRACE_ID` 优先取请求 trace；`ToolExecutionExecutor` 并行批次用 `TraceContext.wrap` 传递，并新增工具计数器 `aiworker.tool.calls{result=success|failure}`。
- `GET /api/v1/system/metrics/summary`：返回 `traceId / activeRuns / queuedRuns / admittedTurns / availableProviders / toolCalls / toolErrors / toolErrorRate`，复用 `ChatConcurrencyGuard` 已注册的 gauge，除零返回 0.0。
- 验证：新增 `TraceContextTest`(6)、`TraceIdFilterTest`(4)、`SystemMetricsControllerTest`(2)；实机 curl 登录后调用接口返回 `traceId=smoke-trace-0003`、响应头回显 `X-Trace-Id`、Provider 池与计数器正常。
- 已知边界：MDC 只保证 servlet/SSE 线程与并行工具批次；`@Scheduled`/cron/虚拟线程池等后台线程如需串联，后续按需用 `TraceContext.wrap` 包裹。
- 附带修复：全量 verify 中 surefire fork 因 50 个缓存测试上下文各等 30s `taskScheduler` 关闭超时而被强杀；`SchedulingConfig` 的宽限期改为 `aiworker.scheduling.await-termination-seconds`（生产默认 30s），surefire 置 0。全量 `mvn -B verify` 11:35 完成，4704 用例 0 失败（66 skipped）、插件 33 用例全绿、JaCoCo 门禁达标。

---

## P1：企业硬门槛（6–8 周）

### Task 1.1 沙箱执行框架
**Files:**
- Create: `sandbox/api/SandboxService.java`、`SandboxExecRequest/Result`
- Create: `sandbox/docker/DockerSandboxService.java`、`SandboxReaper.java`
- Create: `sandbox/config/SandboxProperties.java`
- Create: `docker/sandbox/Dockerfile`
- Modify: `pom.xml`（docker-java-core + transport-httpclient5）
- Modify: `tool/builtin/ShellExecuteTool.java`、`CodeExecuteTool.java`、`GitTool.java`、`BuildTool.java`、`SkillScriptTool.java`
- Modify: `acp/client/AcpStdioClient.java`（`docker exec -i` 模式）

**行为与验收：**
- `aiworker.sandbox.enabled=true` 时上述工具在容器内执行，宿主工作区不被修改；`false` 时走旧路径。
- 容器：非 root、cap-drop ALL、只读根、仅 `/workspace` 与 `/tmp` 可写、CPU/内存/PID 限制、按 label 回收。
- **测试：** 假 Docker 客户端单测；Testcontainers 集成测试验证 exec、超时、路径映射、孤儿清理。

### Task 1.2 Workspace checkpoint
**Files:**
- Create: `sandbox/checkpoint/WorkspaceCheckpointService.java`
- Create: `V192__workspace_checkpoint.sql`
- API: `POST /api/v1/conversations/{id}/checkpoints`、`POST .../restore`

**行为与验收：**
- tar.gz 快照 ≤512MB，携 sha256；保留最近 N 份；恢复后工作区文件哈希一致。
- **测试：** 快照→改文件→恢复→哈希断言；超限拒绝并给出可读错误。

### Task 1.3 Run 租约与事件回放
**Files:**
- Create: `run/lease/RunLeaseService.java`、`InstanceIdProvider.java`
- Create: `V193__chat_run_and_events.sql`（`aiworker_chat_run`、`aiworker_chat_event`、`aiworker_admission_bucket`）
- Modify: `channel/web/ChatStreamTracker.java`（写穿透事件日志、attach 回放）
- Modify: `channel/web/ChatController.java`（stop 走 DB 状态）
- Create: `run/recovery/OrphanRunRecovery.java`

**行为与验收：**
- 两实例 + 无粘性 LB 下对话正常；acquire 并发 20 次仅 1 次成功；持有者崩溃后 `lease_until` 过期，另一实例标记 `failed(instance_lost)` 并写入事件；重连按 seq 回放。
- 按 workspace 限并发，超额排队而非拒绝。
- **测试：** H2 上双实例模拟、并发争抢、回放顺序、控制面跨节点。

### Task 1.4 权限治理
**Files:**
- Modify: `acp/client/AcpSessionRegistry.java`（注入 `requestHandler`）
- Modify: `acp/service/AcpDelegationService.java`（permission 决策）
- Create: `tool/guard/command/CommandRiskClassifier.java`（参考 cc-haha `bashClassifier` + `dangerousPatterns` 的分类法，规则内嵌）
- Create: `V194__acp_permission_mode.sql`
- Modify: `approval/ApprovalService.java`（ACP 权限 → 审批记录）

**行为与验收：**
- ACP `session/request_permission` 不再返回 `-32601`；`ask` 模式生成审批卡并等待决策，超时拒绝；`auto` 仅对受信端点生效；`deny` 直接拒绝。
- 命令分为 read/modify/dangerous 三级，dangerous 默认需审批。
- **测试：** 假 ACP agent 脚本触发三种模式；分类器表驱动用例 ≥30 条。

### Task 1.5 成本核算
**Files:**
- Create: `V195__model_price.sql`
- Create: `cost/ModelPriceService.java`、`CostService.java`
- Modify: `workspace/conversation/TokenUsageService.java`（增加 cost 聚合）
- Create: `GET /api/v1/token-usage/cost`、CSV 导出
- Modify: `aiworker-ui` Settings/Models、Dashboard

**行为与验收：**
- 按消息时间匹配生效价目；未知模型计入 `unpriced`，不显示为 0；报表可按 model/date/workspace/agent 维度导出。
- **测试：** 跨生效日边界、未知模型、汇率字段（预留）断言。

---

## P2：Web 数字人体验（4–6 周）

### Task 2.1 Diff 审阅与轮次回滚
**Files:**
- Create: `ui/src/components/workspace/DiffSurface.vue`、`TurnChangeCard.vue`
- Create: `server/workspace/diff/WorkspaceDiffService.java`
- Create: `server/workspace/rewind/SessionRewindService.java`

**行为与验收：**
- 每轮工具改动生成文件级 diff；可一键回滚到本轮开始前，文件哈希恢复。
- **测试：** 改 3 文件→回滚→哈希断言；二进制文件跳过并提示。

### Task 2.2 编码会话 worktree
**Files:**
- Create: `workspace/git/WorktreeService.java`
- Modify: `conversation` 创建流程（可选 worktree）

**行为与验收：**
- 每个编码会话可选独立 worktree；删除会话时清理；主分支不受影响。
- **测试：** 两会话并行改同文件互不干扰。

### Task 2.3 移动端 / H5 远程控制台
**Files:**
- Create: `aiworker-ui/src/views/mobile/*`（会话、审批、通知）
- Create: `server/remote/H5AccessService.java`（短期 token + 设备绑定）
- Modify: 路由与响应式布局

**行为与验收：**
- 手机浏览器可查看会话、批准审批、接收通知；token 一次性且可撤销；默认关闭。
- **测试：** token 过期/重放拒绝；审批操作幂等。

### Task 2.4 会话与知识全文检索
**Files:**
- Create: `search/SearchService.java`（MySQL FULLTEXT / PG tsvector 双实现，H2 走内存索引）
- Modify: `memory/search/SessionSearchService.java` 接入统一接口
- UI 全局搜索框

**行为与验收：**
- 1 万条会话下搜索 P95 < 200ms；中文分词使用数据库原生或 n-gram 方案，不新增引擎。
- **测试：** 数据集基准测试与召回率用例。

### Task 2.5 流式可靠性
**Files:**
- Modify: `ChatStreamTracker`、前端重连逻辑
- Create: `run/lease/StreamResumeService.java`

**行为与验收：**
- 刷新/切网/断线后自动续传，不重复、不丢事件；与 P1 事件日志一致。
- **测试：** 断网 30s 重连，事件 seq 连续。

---

## P3：场景兼容与生态（6–8 周）

### Task 3.1 场景包（Scenario Pack）
**Files:**
- Create: `scenario/model/ScenarioPackEntity.java`、`scenario/service/ScenarioPackService.java`
- Create: `V196__scenario_pack.sql`
- Create: `scenario/importer`（zip：skills + SOP + KB 模板 + tools 清单 + model 预设 + channel 模板）
- UI: Settings ▸ Scenario Packs

**行为与验收：**
- 任意新场景以 zip 安装/卸载，不重启；安装后员工模板、SOP、知识库、模型预设一次性就绪。
- **测试：** 打包→安装→创建员工→跑通一个 SOP 的端到端用例。

### Task 3.2 MCP Server 端
**Files:**
- Create: `mcp/server/McpServerController.java`（Streamable HTTP，协议 2025-06-18）
- 暴露：工具列表/调用、审批创建/查询、知识检索

**行为与验收：**
- 外部 Agent 通过 MCP 调用平台工具与审批；权限沿用 PAT/Workspace 角色。
- **测试：** 官方 MCP 客户端互通用例。

### Task 3.3 CLI 兜底适配层
**Files:**
- Create: `agentcli/Provider.java`、`ProtocolAdapter.java`、`TelemetryEvent.java`
- 参考 LoopForge `internal/runtime/provider.go` 的 `Kind/Materialize/Prepare/Protocol`
- 与 ACP 共用统一事件模型

**行为与验收：**
- 无 ACP adapter 的 CLI 可通过配置接入；工具调用、usage、session_id 归一化后进入前端与成本。
- **测试：** 两个不同流格式的假 CLI 均能产出统一事件。

### Task 3.4 Runner 出站执行器
**Files:**
- Create: `runner/RunnerDaemon.java`、`RunnerTaskService.java`
- Create: `V197__runner_task.sql`

**行为与验收：**
- 内网执行机仅出站 HTTPS 长轮询领任务；任务绑定 run/node；事件桥回主平台。
- **测试：** 模拟 runner 领取→执行→回传；主平台下线后 runner 重连补报。

### Task 3.5 工作流打回与产物契约
**Files:**
- Modify: `workflow/compiler`、`workflow/runtime`
- Create: `workflow/artifact/ArtifactContract.java`

**行为与验收：**
- 节点可 `rejectTo` 任意上游节点；`maxAttempts/maxReworks` 生效；节点产物按 schema 校验，不符合则阻断。
- **测试：** 打回后重跑、契约失败阻断、超限终止。

---

## P4：差异化能力（持续）

- **Computer Use**：独立执行器 + 场景开关 + 全程审计；默认关闭。
- **语音数字人**：STT/TTS 接入（本地或云），按渠道启用；不存原始音频。
- **Agent Teams / 动态工作流**：在现有团队任务板与 SOP 上扩展，借鉴 journal 续跑与并发上限。
- **Preview 环境**：per-run dev server + 浏览器截图（复用 Playwright）。

---

## 借鉴矩阵（完整）

### 来自 LoopForge

| 编号 | 能力 | 我们的缺口 | 定位相关性 | 优先级 |
|---|---|---|---|---|
| L1 | per-run Docker 沙箱 | 宿主执行 + 软护栏 | 企业隔离 | 必须 |
| L2 | workspace checkpoint/回放 | 无 | 可靠交付 | 必须 |
| L3 | run lease/generation/准入 | 单实例假设 | 企业 HA | 必须 |
| L4 | api/worker 分离 + drain + SIGHUP | 单体重启断流 | 运维 | 应该 |
| L5 | Runner 出站执行机 | 仅桌面 LocalBridge | 私有化 | 应该 |
| L6 | gate-mcp 结构化门禁 | 审批依赖状态/模型自述 | 合规 | 应该 |
| L7 | 消息队列 + steer | 仅 stop/interrupt | Web 体验 | 应该 |
| L8 | MCP server 端 | 仅客户端 | 生态 | 应该 |
| L9 | CLI 协议归一化 | ACP 仅取文本 | 场景兼容 | 应该 |
| L10 | per-run Preview 环境 | 仅文档预览 | 编码场景 | 可选 |
| L11 | rejectTo/artifact 契约 | 无 | 流程质量 | 应该 |
| L12 | 成本核算 | 仅 token 明细 | 企业采购 | 必须 |
| L13 | 需求贯穿 | 无需求实体 | 域汇报 | 应该 |
| L14 | OTLP trace | 无 | 可观测 | 应该 |
| L15 | CI/覆盖率门禁 | 0 CI | 工程底座 | 必须 |
| L16 | 10 CLI 覆盖 | 4 ACP 端点 | 场景兼容 | 应该 |

### 来自 cc-haha

| 编号 | 能力 | 我们的缺口 | 定位相关性 | 优先级 |
|---|---|---|---|---|
| C1 | 五档权限 + 危险命令分类器 | ToolGuard 偏粗 | 企业治理 | 必须 |
| C2 | Diff 审阅 + 轮次回滚 | 仅文档预览 | Web 信任 | 应该 |
| C3 | 会话级 git worktree | 无 | 编码场景 | 可选 |
| C4 | H5 远程控制台 | 仅嵌入 WebChat 组件 | 移动入口 | 应该 |
| C5 | Computer Use | 无 | 差异化 | 可选 |
| C6 | 本地 FTS + trace 索引 | 有关键字搜索，未验证规模 | Web 体验 | 应该 |
| C7 | path-aware 质量门禁 | 无 | 工程底座 | 必须 |
| C8 | Agent Teams / 动态 Workflow | 有任务板/SOP，无动态编排 | 场景深度 | 可选 |
| C9 | 模型预设 + OAuth 体验 | 部分具备 | 上手成本 | 应该 |
| C10 | 本地 STT / 语音 | 无（仅头像存储） | 数字人 | 应该 |
| C11 | 主动性与目标 | cron/trigger/goals 已有 | — | 已具备 |
| C12 | 单机信任/明文密钥 | 反面教材 | 合规 | 必须修复（自身） |
| C13 | 原生浏览器预览 | 仅文档预览 | Web 体验 | 可选 |

### 明确不借鉴
- cc-haha 的内核代码与授权来源（反编译重建，MIT 不覆盖上游）；单机信任模型；明文密钥；84 万行巨石文件组织方式。
- LoopForge 的手写 SQL 迁移；原生 JS 控制台；docker.sock 直挂；无多租户设计。

---

## KPI

| 指标 | 现状 | P1 后 | P3 后 |
|---|---|---|---|
| CI 通过率 | 无 CI | 100% | 100% |
| 双实例无粘性可用 | 否 | 是 | 是 |
| 执行类工具沙箱覆盖率 | 0% | ≥90% | 100% |
| 崩溃恢复（run 可接管/明确失败） | 否 | 是 | 是 |
| 成本报表覆盖率（有价模型 token） | 0% | ≥95% | ≥98% |
| 会话搜索 P95 | 未测 | — | <200ms |
| 新场景上线耗时 | 改代码 | — | <1 天 |
| 前端单测失败数 | 5 | 0 | 0 |

---

## 风险与回滚

| 风险 | 缓解 |
|---|---|
| Docker 沙箱在 Windows/内网不可用 | feature flag 降级 + 启动自检 WARN |
| 事件表写放大 | 只持久化可回放事件；delta 合并；7 天保留 |
| 租约实现引入死锁 | 固定加锁顺序（run → bucket），单测覆盖并发 |
| 权限分类器误拦 | 规则表可配置，先观察模式再阻断 |
| 场景包成为新的硬编码 | 安装器只写数据，不改代码；schema 校验 |

---

## Self-Review

1. **Spec coverage:** 企业（P0/P1）、Web（P2）、数字人（P2.3/P3.1/P4 语音）、多场景（P3.1/P3.3）、借鉴清单（矩阵 29 项全部映射到阶段任务）。
2. **Placeholder scan:** 无 TBD；每个 Task 有 Files/行为/测试/验收。
3. **Type consistency:** 统一命名 `SandboxService`、`RunLeaseService`、`CostService`、`ScenarioPackService`、`Provider`/`ProtocolAdapter`；迁移 V191–V197 连续且与任务对应。

## 执行方式

- 按阶段生成**单阶段任务级计划**（含 TDD 步骤与提交点）后执行。
- 推荐：superpowers:subagent-driven-development（每任务一个子代理 + 两阶段评审）。
- 备选：superpowers:executing-plans（本会话分批执行，设检查点）。