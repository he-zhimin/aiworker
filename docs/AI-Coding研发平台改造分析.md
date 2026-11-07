# 基于 aiworker 改造 AI Coding 全链路研发平台 —— 详细分析文档

> 版本: v2.0
> 日期: 2026-08-13
> 状态: 规划分析(待评审)
> 目标: 在现有 Kingaiworker 企业级 AI Agent 平台基础上,改造为"一站式需求至交付全自动化 AI 研发协作平台"
> 方案基调: **复用现有机制,不新增领域包** —— 员工靠配置、链路靠 workflow、缺口以轻量能力点(tool / 步骤 / 单类修改)补齐

---

## 📋 目录

1. [项目现状与定位](#1-项目现状与定位)
2. [改造总判断](#2-改造总判断)
3. [MVP 需求 → 现有资产复用地图](#3-mvp-需求--现有资产复用地图)
4. [必须补齐的 3 个能力点](#4-必须补齐的-3-个能力点)
5. [推荐改造架构(轻量方案)](#5-推荐改造架构轻量方案)
6. [8 阶段流程与底层机制的映射](#6-8-阶段流程与底层机制的映射)
7. [MVP 分期落地路径](#7-mvp-分期落地路径)
8. [关键决策点与风险](#8-关键决策点与风险)
9. [附录:关键代码事实清单](#9-附录关键代码事实清单)
10. [代码事实实测核验结论(2026-08-13)](#10-代码事实实测核验结论2026-08-13)

---

## 1. 项目现状与定位

aiworker 当前是一个**企业级 AI Agent 平台**(数字员工 / "超级大脑"),核心能力:

| 能力 | 说明 |
|---|---|
| Agent 运行时 | StateGraph 的 ReAct 与 Plan-Execute 两种执行模式,子 Agent 委派、上下文预算、进度追踪 |
| 多模型故障转移 | 14+ LLM 供应商链式路由 + 健康追踪 + 冷却(ProviderRouter / MultimodalRouter) |
| ACP 桥接 | 通过 stdio 子进程调用 Claude Code / Codex,指定工作目录执行编程任务 |
| 工作流引擎 | Pebble DSL 状态机,支持发布/暂停/恢复、ACL 校验、人工审批恢复桥、payload 存储 |
| 审批体系 | 工具调用审批、授权授予、决议日志、自动放行安全底线 |
| 审计 + RBAC + SSO | 多角色权限、全操作审计日志 |
| 知识库 | LLM Wiki 结构化页面、嵌入检索、引用溯源、页面转换 |
| 工具注册机制 | `tool/ToolRegistry` + 各类工具(builtin/local/search/document...)可注册给 Agent |
| 五大交付表面 | Web 控制台、桌面端(Electron+JRE)、WebChat Widget、8 大 IM 渠道、插件 SDK |
| 技术底座 | Spring Boot 3.5 + Java 21 + Vue 3 + MyBatis-Plus + Flyway(H2/PostgreSQL/MySQL) |

**目标定位转变**:从"通用 AI 助手平台"垂直化为"AI Coding 研发协作平台"。二者共享同一底座,改造是**域名化应用 + 少数能力点**,而非从零重建。

---

## 2. 改造总判断

**核心结论:员工与链路编排完全复用现有机制,不新增领域包;真正要补齐的是 3 个能力点。**

- ✅ **员工 = 配置而非代码**:4 个员工(梳理/方案/编码/评审)就是 4 条 `AgentEntity` 记录,各配 systemPrompt + 工具开关 + 知识库,零新增 Java。
- ✅ **链路 = 现有 workflow 引擎**:`workflow/runtime/AgentInvoker`(工作流里调员工)+ `workflow/runtime/ApprovalResumeBridge`(人工审核工具关卡)均现成,8 阶段直接编排。
- ✅ **需求/方案文档 = 复用现有存储**:`workflow/model/WorkflowPayloadEntity` 现成 blob 存储,直接存结构化需求/方案,不需要新建领域实体。
- ⚠️ **3 个能力点需补齐**(以 tool / 步骤 / 单类修改的轻量形式,不建包):
  1. **Git 分支 / 出 PR**(当前为空)
  2. **CI/CD 测试发布**(当前为空)
  3. **ACP 编码员工异步化**(当前为同步 5 分钟超时)

---

## 3. MVP 需求 → 现有资产复用地图

| MVP 需求点 | 现有资产 | 复用方式 | 状态 |
|---|---|---|---|
| 4 类员工(梳理/方案/编码/评审) | `agent/model/AgentEntity.java` | 插 4 条 AgentEntity 记录,各配 systemPrompt + 工具开关 + 知识库 | ✅ 现成 |
| AI 编码能力 | `acp/client/AcpStdioClient.java` + `acp/service/AcpDelegationService.java` | 编码员工作工具调用 ACP repository,cwd 指向 Git 工作区 | ⚠️ 需异步化 |
| 多模型兜底 | `llm/routing/ProviderRouter`、`MultimodalRouter` | 直接复用,4 员工自动获得多渠道兜底 | ✅ 现成 |
| 员工间委派 | `agent/delegation/SubagentRegistry` | 子 Agent 注册/心跳/暂停父级 | ✅ 现成 |
| 人工审核关卡(阶段 3/5/7) | `approval/` + `workflow/runtime/ApprovalResumeBridge` | workflow 暂停节点 + 审批事件恢复 | ✅ 现成 |
| 权限多角色 | `auth` + RBAC + SSO | 复用,新增业务/产品/技术/研发角色 | ✅ 现成 |
| 全链路日志 | `audit/` + `approval/grant/ApprovalResolutionLog` | 复用审计框架,补需求维度日志 | ✅ 现成 |
| 企业资产知识库 | `wiki/`(页面/嵌入/引用/转换) | 作为存量代码、历史需求/方案的检索底座 | ✅ 现成(需导入) |
| 流程配置中心(节点开关) | `workflow/`(Pebble DSL、发布/恢复) | 复用为 8 阶段状态机 + 节点启停 | ✅ 现成 |
| 需求/方案结构化文档 | `workflow/model/WorkflowPayloadEntity` | 存 blob 进 workflow payload | ✅ 现成 |
| 代码仓库打通(分支/PR) | —— | **新增一个 Git tool**,注册给编码员工 | ❌ 能力点 |
| CI/CD 测试发布 | —— | **新增一个 tool / workflow 步骤**,挂到阶段 8 | ❌ 能力点 |
| ACP 长任务 | `acp/service/AcpDelegationService` | **改单类**,同步短 prompt → 异步长会话 | ⚠️ 能力点 |

---

## 4. 必须补齐的 3 个能力点

> 设计原则:以**轻量能力点**形式融入现有机制,不新增领域包。Git 与 CI/CD 做成 `tool/` 下的工具(复用 ToolRegistry 注册 + 工具审批),ACP 异步化只改一个类。

### 能力点 1:Git 分支 / 出 PR(当前为空,最关键)

现状:全项目无任何操作代码仓库的依赖(JGit / GitLab / GitHub API 都没有)。`AcpDelegationService` 只能传 `cwdHint` 让 Claude Code 在目录里干活,但"改完的代码 → clone 仓库 → 建分支 → 提交 → 推 PR"这段自动化不存在。

**实现方式(轻量)**:
- 新增一个 **Git tool**(放进 `tool/local/` 与现有 local 工具同级),能力:
  - clone 远程仓库到工作区 / 解析现有工作区
  - 按需求建分支、提交变更、推送远程
  - 创建 / 更新 / 关闭 Pull Request
  - 同步代码变更记录到审计
- 通过现有工具绑定机制注册给**编码员工**(AgentEntity 的 tools 开关)。
- 依赖:引入 JGit 或 GitLab / GitHub API 客户端。

### 能力点 2:CI/CD 测试发布(当前为空)

现状:平台未对接任何 CI 系统,阶段 8 无法落地。

**实现方式(轻量)**:
- 新增一个 **CI/CD tool**(或 workflow 步骤),能力:触发流水线(单元测试 / 集成测试)、轮询结果、触发发布、回写闭环状态。
- 先抽象接口,再提供 GitLab CI / Jenkins 等适配器。
- MVP 阶段可先做"串接现有测试执行 + 发布标记",不追求完整 CD 编排。

### 能力点 3:编码员工 ACP 异步化(已有,需加强)

现状:`AcpDelegationService.PROMPT_TIMEOUT = 5 分钟`,同步单次 prompt。编码员工在一整个仓库上写完整需求代码大概率超时。

**实现方式(轻量)**:
- 只改 `AcpDelegationService`(或在其上扩展),把编码员工的调用从"同步短 prompt"升级为**异步长会话**——分步、可中断、可续跑,复用 `SubagentRegistry` 已有的心跳 / 暂停机制思想。

---

## 5. 推荐改造架构(轻量方案)

**不新增任何领域包。** 全部改造落在现有结构与机制内:

```
aiworker-server/src/main/java/com/aiworker/
├── agent/                  # 员工(复用,不改)
│   └── model/AgentEntity   # 4 员工 = 4 条配置(梳理/方案/编码/评审)
├── workflow/               # 链路(复用,不改)
│   ├── runtime/AgentInvoker        # 工作流里调用员工
│   ├── runtime/ApprovalResumeBridge# 人工审核关卡
│   └── model/WorkflowPayloadEntity # 需求/方案文档存储
├── acp/                    # ACP 桥接
│   └── service/AcpDelegationService  # ⚠️ 改单类:同步→异步长会话
└── tool/                   # 工具注册(复用)
    └── local/              # ★ 新增 Git tool(能力点1)
    └── ...                 # ★ 新增 CI/CD tool(能力点2)
```

改动清单:
1. **配置**:4 条 AgentEntity(员工)+ 多个 workflow(8 阶段链路)+ 角色权限。
2. **新增 2 个 tool**:Git tool、CI/CD tool。
3. **改 1 个类**:AcpDelegationService 异步化。
4. **UI**:`aiworker-ui` 新增"需求门户":需求看板、需求详情、审批收件箱(zReuse 现有)、评审报告、全链路时间线。

---

## 6. 8 阶段流程与底层机制的映射

| 阶段 | 业务动作 | 承载机制 | 状态 |
|---|---|---|---|
| P1 业务提交原始需求 | 前端提交文字/截图/原型/附件 | workflow payload(存需求) | ✅ 复用 |
| P2 需求梳理员工 | 检索资产库、补全边界、标准化输出 | AgentEntity(梳理) + wiki 知识库 | ✅ 复用 |
| P3 产品负责人审核 | 驳回/修改/通过 | workflow 暂停节点 + ApprovalResumeBridge | ✅ 复用 |
| P4 方案员工 | 输出技术方案 | AgentEntity(方案) | ✅ 复用 |
| P5 产品+技术联合评审 | 驳回/微调/通过 | 双人审批关卡 | ✅ 复用 |
| P6 编码员工 | 读规范、写代码、建分支出 PR | AgentEntity(编码) + ACP 异步 + **Git tool** | ⚠️ 编码现成/Git新建 |
| P7 双层代码评审 | 评审员工扫描 + 研发人工复核 | AgentEntity(评审) + 评审关卡 | ⚠️ 部分 |
| P8 自动化测试发布 | 单测/集成测试 + 发布归档 | **CI/CD tool** | ❌ 能力点 |

**审核关卡通用模式**:每个阶段 3/5/7 的人工审核 = 一个 workflow 暂停节点,操作员在审批收件箱操作 → `ApprovalResumeBridge` 把决议映射为 APPROVED/REJECTED/TIMEOUT → 恢复工作流。这一模式已现成。

---

## 7. MVP 分期落地路径

### P1:底座补齐(阶段 1-2 + 产品审核)
- 定 4 条员工配置(AgentEntity)+ 需求梳理 workflow
- 需求提交 / 梳理链路 + 产品审核工具关卡
- 存量代码 / 规范半自动导入 wiki
- 引入 Git 依赖,搭 Git tool 骨架

### P2:核心闭环(阶段 4-7)
- 方案员工 + 产品/技术双人评审关卡
- 编码员工:ACP 异步化 + Git tool 完整(clone/分支/提交/PR)
- 评审员工 + 研发人工复核关卡
- **此处单独验证编码员工在真实仓库的可用性,不要提前铺开**

### P3:收尾(阶段 8)
- CI/CD tool(单测/集成测试/发布)
- 全链路归档 + 检索 + 数据统计
- 流程配置中心(各节点开关)

---

## 8. 关键决策点与风险

### 决策点
1. **Git 对接方式**:推荐先接**存量代码仓库所在平台**(GitLab 或 GitHub API),JGit 仅用于本地分支/提交;CI/CD 先抽象接口,后接具体产品。
2. **Git / CI/CD 做成 tool 而非 workflow 步骤**:tool 复用现有工具注册 + 工具审批机制,更贴近现有架构;若后续动作需条件分支,再考虑 workflow 步骤。
3. **代码评审质量门**:MVP 先做"规则评分 + 人工放行";安全漏洞扫描对接已有工具(SonarQube/SAST),不自研扫描器。
4. **员工与 ACP endpoint 的映射**:4 个员工各绑定独立 AcpEndpointEntity(独立 Claude Code 子进程),或共享一个按任务区分。

### 主要风险
- **编码员工的真实可用性**(读取仓库规范 + 复用存量代码 + 生成配套单测)最难,建议 P2 单独验证。
- **5 分钟同步超时**对长任务不适用,异步化是 P2 前提。
- **存量资产质量**:知识库导入质量直接影响所有 Agent 的上下文,需先治理再使用。

---

## 9. 附录:关键代码事实清单

| 文件 | 证明的事实 |
|---|---|
| `agent/model/AgentEntity.java` | 员工模型:name/agentType/systemPrompt/modelName/workspaceBasePath/primaryKbId/工具开关 |
| `acp/client/AcpStdioClient.java` | ACP stdio 客户端:`spawn(command, cwd)`、`newSession(cwd)`、`sendRequest` |
| `acp/service/AcpDelegationService.java` | 员工调用入口:`prompt(endpointName, userPrompt, cwdHint)`,PROMPT_TIMEOUT=5min(同步,待改) |
| `acp/service/AcpEndpointService.java` | ACP endpoint 管理(多实例 = 多 Claude Code 子进程) |
| `acp/service/AcpRuntimeSupport.java` | 工作目录解析、认证错误翻译 |
| `agent/delegation/SubagentRegistry.java` | 子 Agent 注册/心跳/暂停父级(异步化可借鉴) |
| `agent/graph/` | StateGraph 的 ReAct / Plan-Execute 运行时 |
| `workflow/` | Pebble DSL 状态机、发布/暂停/恢复、AgentInvoker |
| `workflow/runtime/ApprovalResumeBridge.java` | 人工审批 → 自动恢复工作流(审核关卡核心) |
| `workflow/model/WorkflowPayloadEntity.java` | 结构化文档 blob 存储(需求/方案可复用) |
| `tool/ToolRegistry.java` + `tool/local/` | 工具注册机制(Git / CI/CD tool 挂载点) |
| `approval/` | 审批决策、决议日志、授权授予 |
| `audit/` | 审计日志 |
| `wiki/` | 知识库页面、嵌入、引用溯源、转换 |
| `llm/routing/ProviderRouter.java` | 多模型链式路由 |
| `skill/installer/GitSkillFetcher.java` | 仅拉 skill 用,非仓库操作(证明 Git 缺口) |

---

_文档结束。任何后续决策变更请在本文件更新,并保持与 `docs/` 目录内其他文档一致。_

---

## 10. 代码事实实测核验结论(2026-08-13)

> 本节为对上述规划的**逐条代码核验结果**,基于 2026-08-13 对 `aiworker-server` 源码的实测。目的:确认"哪些需求点已满足(直接复用)、哪些需最小改动补齐",避免改造误判。

### 10.1 需求点符合度总表

| 需求点(按前文 8 阶段+底层支撑) | 现有代码事实 | 符合度 | 需要的最小改动 |
|---|---|---|---|
| 4 类员工(梳理/方案/编码/评审) | `AgentEntity` 字段齐全(systemPrompt/agentType/workspaceBasePath/primaryKbId/modelName/退出开关);工具经 `AgentBindingService.getEffectiveToolNames` 绑定,不在实体上 | ✅ 可复用 | 仅插 4 条 AgentEntity 配置 + 绑定工具/知识库;**注意 agentType 仅 `react`/`plan_execute` 二元**,4 类角色靠 prompt+工具+知识库区分,**无需新增 agentType** |
| 员工间委派 | `SubagentRegistry`(内存注册/中断/按父会话暂停)+ `SubagentHeartbeat`(30s 心跳/stale 检测)+ 多级树身份 | ✅ 可复用 | 无 |
| Agent 执行引擎 | `AgentGraphBuilder` 二分发:`plan_execute`→`StateGraphPlanExecuteAgent`,其余→`StateGraphReActAgent`;均支持工具调用、maxIterations、上下文裁剪 | ✅ 可复用 | 无 |
| AI 编码能力 | `AcpStdioClient`(stdio JSON-RPC,可 spawn/init/newSession/sendRequest)+ `AcpDelegationService.prompt(endpointName,userPrompt,cwdHint)` | ⚠️ 需改动 | **改单类 `AcpDelegationService`**:同步 5min 超时 → 异步长会话;当前**每次调用 spawn 新进程、无 sessionId 缓存、无流式转发**(代码注释已标注 follow-up) |
| 多模型兜底 | `llm/routing/ProviderRouter` + `MultimodalRouter`(链式路由+健康+冷却) | ✅ 可复用 | 无 |
| 8 阶段链路编排 | `WorkflowRunner` 线性执行器:sequential/fan_out/collect/conditional/await_approval/dispatch_channel/write_memory 七种节点,Pebble 表达式,发布/暂停/恢复 | ✅ 可复用 | 无(`loop` 为 v1 延期,回退重试用 conditional 模拟) |
| 人工审核关卡(阶段3/5/7) | `await_approval` 节点 + `ApprovalResumeBridge`(决策→APPROVED/REJECTED/TIMEOUT→恢复)双通道(REST+收件箱) | ✅ 可复用 | **注意:单人工关卡,无多人会签**;联合评审(产品+技术)需在审查节点上扩展组审批,或串两个 await_approval |
| 需求/方案结构化文档 | `WorkflowPayloadEntity`(payloadUri+contentBytes+storageKind+sha256)+ `PayloadStore.storeJson/readJson` | ⚠️ schema 需约定 | 不新建领域包,复用 blob,自定"需求/方案"JSON schema;注意硬上限,大文档走 fs/s3 |
| 工具注册/绑定/审批/护栏 | `ToolRegistry`(@Tool Bean/MCP/Plugin 三源)+ `AgentToolBinding` + `ToolGuardEngine`(凭据/路径/写文件护栏)+ `ApprovalWorkflowService` | ✅ 可复用 | 新 tool 只需 `@Component`+`@Tool`,Spring 自动发现,DB 加行开关 |
| 企业资产知识库 | `wiki/`:页面/原始素材/分块嵌入 + `HybridRetriever`(KEYWORD/SEMANTIC/HYBRID)+ 引用溯源 + `WikiDirectoryScanService` 目录扫描 + `WikiSourceWatcherService` 定时同步 | ✅ 可复用 | 把存量代码/历史需求目录扫入 wiki 即可;Agent 已有 `wiki_search_pages` 工具 |
| 审计+全链路日志 | `AuditEventService.record`(action/resourceType/resourceName/detailJson)+ `ApprovalResolutionLog`(decisionSource) | ✅ 可复用 | 扩展语义:`resourceType` 加 REQUIREMENT/TASK/BUILD/TEST,detailJson 承载需求维度明细 |
| 多角色权限 | `RoleCapabilities`(viewer/member/admin/owner)+ `@RequireWorkspaceRole` + SSO(`SsoProvider` 接口,已实现飞书) | ⚠️ 需配置 | 新增"业务/产品/技术/研发"角色映射(或复用 member/admin 层级),配置到各审核节点 |
| Git 分支/出 PR | **无任何 Git 依赖**(JGit/GitLab/GitHub API 均无;唯一 `GitSkillFetcher` 仅拉 skill);`AcpRuntimeSupport.resolveCwd` 只解析目录,不 clone/不提交 | ❌ 能力点 | **新增 Git tool + 引入依赖**(JGit 或 GitLab/GitHub API),注册给编码员工 |
| CI/CD 测试发布 | **无任何 CI 对接**(搜 jenkins/gitlab-ci/actions 均无命中;代码中 "pipeline" 均指 Agent 推理流水线) | ❌ 能力点 | **新增 CI/CD tool**,抽象接口后接适配器 |
| 流程配置中心(节点开关) | workflow 发布/恢复 + `aiworker_tool.enabled` 开关 + Agent 退出开关 | ✅ 可复用 | 无 |

### 10.2 最少改动清单(与第 4 节一致,补充 2 处)

总结:8 阶段链路、人工审核、知识库、审计、工具体系**全部现成**,真正要动代码的只有 **2 个新 tool + 1 个类改造**,外加 **2 处既有机制上的小扩展**:

1. **新增 `Git tool`**(`tool/local/` 同级 + 引入 JGit/GitLab/GitHub 依赖)—— 最关键,当前为空。
2. **新增 `CI/CD tool`** —— 当前为空。
3. **改 `AcpDelegationService` 单类** —— 同步→异步长会话(会话缓存/续跑)。
4. **扩 `await_approval` 支持组审批/会签**(或串联两个审核节点)→ 支撑阶段5 产品+技术联合评审。
5. **约定需求/方案 payload schema** + **审计 `resourceType` 语义扩展** → 全链路可追溯。

> 其余全部为**配置成品**(AgentEntity 记录、workflow 定义、角色映射、知识库导入),不产生改动。

### 10.3 关键风险复核

- **编码员工真实可用性**:当前 ACP 是无会话缓存的单次调用,且无 Git 层,在真实仓库写完整需求代码是目前最大不确定项 —— 与规划 P2 阶段单独验证一致。
- **5 分钟同步超时**:已确认 `PROMPT_TIMEOUT=Duration.ofMinutes(5)`,`sendRequest` 用 `future.get(timeout)` 同步阻塞,`agent_message_chunk` 累计进本地 buffer 不逐块回传 —— 异步化是编码前置条件。
- **联合评审会签**:核验发现 `await_approval` 是单人关卡,阶段5 的"产品+技术负责人联合评审(全票通过)"无法直接映射,需扩展 —— 这是规划文档未点明的一个真实缺口。

_核验于 2026-08-13,基于 `aiworker-server` 当前 main 分支源码。_
