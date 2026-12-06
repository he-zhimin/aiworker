# AI Coding 研发平台 · 需求域改造设计(业务域员工 + 需求知识库 + 调度 + 成本)

> 版本: v1.0
> 日期: 2026-08-13
> 阶段: 需求域扩容设计(递归到 `AI-Coding研发平台改造分析.md` 的 P2/P3)
> 目标: 在"4 类员工 + 8 阶段 workflow"基础上,按业务域(Demo 及其他业务域)划分员工、建立需求管理域知识库、实现需求生命周期可控调度(排队/取消/召回)、并提供成本与人天对比总览
> 方案基调: **新增一个需求领域实体 + 轻量调度器 + 少量 tool**,执行仍复用现有 workflow/agent 引擎

---

## 1. 背景与目标

前一版设计(`AI-Coding研发平台改造分析.md`)已论证:8 阶段链路、人工审核、知识库、审计、工具体系均可复用现有机制,仅需补 Git / CI/CD 两个 tool 并对 `AcpDelegationService` 异步化。

本设计在此基础上,承接三处用户新诉求,并对"域内多需求并发"给出隔离与合并方案:

1. **员工按业务域划分**(Demo 及其他业务域 等),业务域驱动员工执行。
2. **需求形成"需求管理域知识库"**,各阶段产物自动沉淀、可检索、可复盘。
3. **需求生命周期可控调度**(草稿→…→已关闭,可取消/召回)+ **成本与人天对比总览看板**。

---

## 2. 核心架构判断

**需求 = 独立领域实体(主记录),执行委托给现有引擎。**

现状需求只是一条 `WorkflowRunEntity`,其内部态(`executing/paused/failed/completed`)无法表达"排队/取消/召回"等业务态。为可控调度,新建轻量 `RequirementEntity` 作为主记录,持有业务状态机;workflow/agent 只负责"某个环节怎么执行"。

```
RequirementEntity(业务态主记录)  ←→  调度器(DomainScheduler)  ←→  WorkflowRun / Agent(执行引擎)
   草稿/…/排队/…/已关闭/已取消                   每域 N 并发位
```

---

## 3. 业务域员工(二维矩阵)

### 3.1 数据层

- `AgentEntity` 加 `business_domain` 列(varchar,枚举 Demo 及其他业务域…),Flyway 迁移。
- 员工 = 4 角色(梳理/方案/编码/评审)× N 业务域,每行 `(agentType, businessDomain)`。
- 新增轻量 `BusinessDomainEntity`(表 `aiworker_business_domain`),存每域配置:
  - `name`(Demo 及其他业务域)、`workspaceId`
  - `codeKbId`(代码资产 KB)、`requirementKbId`(需求 KB)
  - `gitRepoUrl`(该域代码仓库)、`baseBranch`(主分支名)
  - `concurrency`(该域并发执行位,默认 1)
  - `unitPricePerM`(每百万 token 单价,可选)

### 3.2 执行驱动(业务域字段的语义)

在现有执行链路上,`businessDomain != null` 时按域配置解析默认目标:

- **知识库**:`AgentWikiKbBinding` 已支持一员工绑多 KB;域员工默认绑定 `codeKbId` + `requirementKbId`,`primaryKbId` 指向主库。
- **cwd**:`AcpRuntimeSupport.resolveCwd` 中,域员工回退到域 `gitRepoUrl` 对应工作区(而非 JVM 目录)。
- **Git**:编码员工在域仓库上操作,分支见 §6。

**改动点**:集中在 `AgentGraphBuilder`(构建 agent 时注入域 KB)+ `AcpRuntimeSupport.resolveCwd`(解析工作区)。两处 `if (businessDomain != null)` 分支即可。

### 3.3 一键建域(BusinessDomainService)

新增 `BusinessDomainService.provision(BusinessDomainProvisionRequest)`,把建域底座封装为**可重复执行**的原子命令,输入 `name`(Demo)、`codeDir`(代码库路径)、`concurrency`(并发位)、`baseBranch`(主分支),自动完成:

1. 建 workspace(若该域不存在),`basePath` 指向 `codeDir`。
2. 建代码资产库 `Demo-代码资产` + 需求库 `Demo-需求`,`updateSourceDirectory(codeDir)` + 开启 watcher 定时同步。
3. 建 4 个域员工(梳理/方案/编码/评审),`agentType` 用 `plan_execute` / `react`,systemPrompt 带域上下文。
4. `AgentBindingService.setKbBindings` 把 4 员工绑上两个 KB,编码员工 `primaryKbId = 代码资产库`。
5. 写 `BusinessDomainEntity` 配置(记下各 id / gitRepoUrl / baseBranch / concurrency)。
6. 幂等:检测到同名域已存在则跳过或报错,不重复建。

对外暴露 `POST /api/v1/business-domains`(一键建域)+ 列表/详情(看板筛选用)。改造启动时用 `data.sql` 或首次调用预置 Demo 及其他业务域 三域。

### 3.4 知识库分层

- **代码资产库**:每域一个 `codeKbId`,`WikiDirectoryScanService` 扫描前后端代码目录 + `WikiSourceWatcherService` 定时同步;测试库连接信息做成一个 wiki 页面。这是员工检索底座。
- **需求 KB**:每域一个 `requirementKbId`(命名如 `Demo-需求`),由 `WikiKnowledgeBaseService.create(...)` 创建。域内需求产物归档于此,靠命名/`pageType` 区分单条需求。

---

## 4. 需求实体与生命周期状态机

### 4.1 `RequirementEntity`(表 `aiworker_requirement`)

| 字段 | 说明 |
|---|---|
| id | 主键 |
| businessDomain | 所属业务域 |
| title / description | 需求标题/原始描述 |
| status | 业务状态(见下) |
| estimatedPersonDays | 人工预估人天(提交时录) |
| requesterUserId | 提交人 |
| workflowRunId | 关联的执行 run(可空) |
| branchName | 该需求 Git 分支 |
| cancelReason | 取消原因 |
| payloaUri / kbPageIds | 结构化需求产物 / 沉淀到需求 KB 的页面 |
| createTime / updateTime | |

### 4.2 状态机

```
草稿 → 提交 → 分析 → 确认 → 排队 → AI编码 → 开发中 → 已完成 → 已关闭
                 │        │
                 └─失败→ 失败待处理 ─ 重试/转人工
```

- **草稿**:业务侧创建,未提交。
- **提交**:提交原始需求,进入【待AI梳理】。
- **分析**:需求梳理员工执行(对应原阶段2)。
- **确认**:产品负责人审核通过(对应原阶段3)。
- **排队**:确认后进入当域调度队列,等待并发位。
- **AI编码**:占用并发位,编码员工执行(对应原阶段6)。
- **开发中**:编码进行中(含代码评审/测试)。
- **已完成**:测试通过,产物沉淀。
- **已关闭**:全流程归档(闭环)。
- **失败待处理**:任一执行环节失败。**处理规则:自动重试 1 次,仍失败则转人工,状态置【失败待处理】。**

**MVP 范围决策(2026-08-13)**:取消/召回**整个功能不在 MVP**——需求一经提交顺序流转到闭环,状态机无取消分支。取消/召回与底层 run 生命周期联动留待 MVP 后。

**失败重试规则**:编码/分析等执行环节失败 → 自动重试 1 次 → 仍失败转人工,状态【失败待处理】,由人工介入处理(修复后重跑或人工关闭)。

---

## 5. 队列调度器(DomainScheduler)

- **每业务域 N 并发执行位**(`BusinessDomainEntity.concurrency`)。
- 调度器扫描各域处于【排队】的需求,按**优先级(提交时间/预估人天)**取前 N 个,占用并发位 → 创建 workflow run 启动编码。
- 编码完成(含失败重试 1 次后)释放并发位 → 调度器取下一个排队需求。
- 实现:轻量 `@Scheduled` 轮询 + 域级槽位计数(可参考 `SubagentRegistry` 的并发/心跳思想),不引入消息队列。

---

## 6. Git 隔离 / 分支 / 合并冲突

### 6.1 隔离
每个需求一个独立分支 `req-<id>`,需求间工作区/分支完全隔离,互不干扰。

### 6.2 合并(Git tool 能力扩展)
- **串行 rebase**:各域维护主分支(`baseBranch`),合并时按优先级串行——需求分支先 rebase 到最新主分支再合并,后合并者自动基于最新主干,最小化冲突。
- **冲突检测**:Git tool 合并前检测冲突;有冲突则不自动合,进入【冲突解决】节点。
- **冲突解决**:AI 编码员工拉两个分支、对比冲突块、生成解决版本,或转人工;解决后提交,作为可追溯改动。冲突解决本身记入审计。

### 6.3 承载
能力点 1 的 Git tool 需扩展出 `rebase` / `merge` / `detectConflicts` / `resolveConflicts` 动作。

---

## 7. 自动沉淀到需求 KB

- workflow 每关键阶段(分析/确认/评审/完成)产出结构化 JSON。
- 新增轻量步骤(或复用现有 `write_memory` 类步骤):自动调用 `WikiKnowledgeBaseService` 在 `requirementKbId` 下创建/更新 wiki 页面,记录该需求本阶段产物。
- 需求 KB 页面按 `req-<id>` 命名规范组织,`pageType` 区分「需求分析/技术方案/评审意见/验收报告」。
- 全链路可追溯:**需求实体(状态) + workflow run(执行) + 需求 KB(产物) + 审计日志(操作)** 四源合一。

---

## 8. 成本与人天 · 总览看板

### 8.1 数据
- **token**:现有 `aiworker_message` 已按消息记录 token(含子 agent 汇入 `DelegatedUsageAccumulator`)。新增"按需求/需求关联的 workflow run 维度聚合 token"查询(现仅支持按时间/模型聚合)。
- **金额**:新增可配置 `unitPricePerM`(每域或平台级),token 数 × 单价 = 折算金额;不做模型级单价(用户决策)。
- **人天**:`RequirementEntity.estimatedPersonDays` 人工预估。

### 8.2 总览看板(只读,复用 workflow run 状态聚合)
| 板块 | 内容 |
|---|---|
| 队列总览 | 各域 排队/进行中/待审核/已闭环 数量卡片 |
| 排队/进行中列表 | 需求、域、当前阶段、提交人、预估人天 |
| 人工审核待办 | 卡在哪个审核节点(复用 paused run + ApprovalResumeBridge) |
| 效率对比 | 预估人天 vs 实际 token vs 折算金额 |
| 闭环趋势 | 按周/月已闭环数、平均耗时 |

> 看板只读展示;**调度控制(排队/取消/召回)走 §4/§5 的需求状态机与调度器**,两者分离。

---

## 9. 改动清单(新增/修改文件)

### 新增
0. **`BusinessDomainService` + `BusinessDomainEntity` + 一键建域 `POST /api/v1/business-domains`**(建 workspace+两KB+四员工+绑定,幂等)。
1. `RequirementEntity` + Mapper + `RequirementService` + `RequirementController`(状态机/取消/召回/看板查询)。
2. `BusinessDomainEntity` + 配置服务。
3. `DomainScheduler`(每域并发调度)。
4. Git tool 扩展:rebase / merge / detectConflicts / resolveConflicts。
5. 需求产物沉淀步骤(write_wiki)。
6. 需求 KB 内容类型(schema)+ 代码资产库导入脚本。

### 修改
1. `AgentEntity` + Flyway 迁移(加 `business_domain`)。
2. `AgentGraphBuilder`(按域注入 KB)。
3. `AcpRuntimeSupport.resolveCwd`(按域解析工作区)。
4. `TokenUsageService`(按需求/工作流 run 维度聚合)。
5. `AcpDelegationService` 异步化(前置能力点)。

### 复用不改
8 阶段 workflow、人工审核关卡、wiki 检索、审计、工具体系、权限。

---

## 10. 分期落地

**落地总策略(2026-08-13):Demo 单域先行验证,再逐步推广。** 先聚焦 Demo 一个域跑通"域底座 → 需求闭环 → 成本看板"完整链路并验证,验证通过后,用同一套「一键建域 + 需求域机制」推广到 其他业务域,避免一次性铺开多个域。

- **MVP 目标**:Demo 域底座建成 + 4 员工在 Demo 域跑通需求→交付闭环 + 失败重试/转人工 + token 成本展示。
- **暂缓**:取消/召回(不做)、联合评审会签(可先串两节点)、CI/CD 完整编排(可先做测试串联)。
- **推广**:Demo 验证通过后,按 `BusinessDomainService` 一键建域复制到 其他业务域。

### Part A(域底座,Demo 先行)
- `business_domain` 字段 + 业务域配置 + 一键建域 `BusinessDomainService`(建 Demo workspace+两 KB+四员工+绑定)。
- Demo 代码资产库导入(前后端代码目录 + 测试库连接信息 wiki 页面)。
- 需求实体与状态机骨架(草稿→…→已关闭 + 失败待处理)。

### Part B(可控调度,Demo 域内)
- DomainScheduler 每域并发队列(N 并发位)。
- 失败自动重试 1 次 → 转人工【失败待处理】。
- 需求看板(Demo 域)。

### Part C(成本与沉淀,Demo 闭环)
- token 按需求聚合 + 单价展示 + 自动沉淀到需求 KB + 总览看板。

### Part D(编码增强,Demo 单域验证核心)
- Git rebase/merge/冲突解决 + ACP 异步化(依赖能力点,Demo 域单独验证编码员工真实可用性)。

---

## 11. 风险与决策

### 风险
1. **编码员工真实可用性**仍是最大不确定项 —— Git 操作 + 异步长会话 + 真实仓库写码,Part D 单独验证。
2. **并发冲突概率**:串行 rebase 已最小化,但大规模并发仍可能频繁冲突,冲突解决质量依赖 AI/人工。
3. **需求 KB 数量**:每域一个需求 KB 粒度适中;若未来需求海量,需再评估拆分。

### 决策点
1. 业务域配置用独立 `BusinessDomainEntity`(已定),不塞 `settingsJson`。
2. 需求产物用"需求实体 + workflow run + 需求 KB + 审计"四源合一(已定)。
3. 调度器用轻量轮询 + 域级槽位,不引入 MQ(可先满足需求,MVP 后视规模升级)。

---

_本设计承接 `AI-Coding研发平台改造分析.md`。任何后续决策变更请在本文件更新,并保持 docs/ 内一致。_
