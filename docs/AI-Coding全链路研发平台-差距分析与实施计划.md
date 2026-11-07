# AI Coding 全链路研发平台 · 差距分析与实施计划

> 日期: 2026-08-27
> 性质: 以《AI Coding 全链路研发平台整体设计思路》为蓝本，对 AIWorker 现状（含已实现领域底座、SRM 试点验证）做逐阶段差距对标，给出分层目标与可执行的实施计划
> 关联文档: `AI-Coding研发平台改造分析.md` / `AI-Coding研发平台-需求域改造设计.md` / `AI-Coding-需求全貌与最终目标整理.md` / `SRM域底座验证记录.md`
> 试点仓库: `D:\repos\srm`（SRM 三仓：cloud-nsrm-front / cloud-srm-project-extend / sdk-project-impl-extend）

---

## 一、执行摘要（先读这段）

**总判断**：蓝图的"编排 + 审批 + 知识库 + 审计"骨架，AIWorker **已具备约 60%**；你的 4 类员工已在 SRM 域配置并部分验证（需求梳理/方案员工能读存量源码、沉淀知识库）。**真正的硬缺口只有四类，按优先级排序**：

| # | 硬缺口 | 影响阶段 | 现状 | 结论 |
|---|---|---|---|---|
| G1 | **编码员工真实可用性**（改 SRM 代码 + 出 PR + 长任务） | 阶段6/7 | ACP 桥是同步单次的（5 分钟超时）；无 Git/PR 工具；编码员工**未深度验证**（文档自认） | ❌ 最大临界项，M0/M1 必须最先打穿 |
| G2 | **测试/发布对 SRM 栈的适配** | 阶段8 | SRM 是 Java8 + 外部 parent POM + MEIQI + Nacos + 达梦老栈，无 in-repo CI、几乎无单测；"单元测试全覆盖"在此仓不现实 | ❌ 需把"自动化测试"重定义为**编译自检 + 静态扫描 + 增量单测 + 人工 merge 交接**，不追求自动化上生产 |
| G3 | **联合评审会签**（产品+技术全票通过） | 阶段5 | `await_approval` 是单人关卡，无法表达"≥2 人并联审批" | ❌ 需扩展组审批或串双节点 |
| G4 | **需求领域实体 + 调度 + 成本看板** | 跨全链路 | `BusinessDomainService.provision` 与 `aiworker_business_domain` 表已实现；`RequirementEntity`/`DomainScheduler`/成本看板 **仅设计未实现** | 🔶 待 Part B~C 落地 |

**一句话路线**：**M0 验证编码员工 → M1 打通 SRM「需求→PR」单域闭环 → M2 补组审批/审计 → M3 需求实体与调度 → M4 构建/测试/静态扫描 → M5 产品化增强 → M6 复制到 TMS/WMS**。

**最大风险提前告知**：SRM 栈无法在本机等价跑通"单元+集成测试"，因此 M1 的试点需求应选择**改动小、可编译、可在本地出验证截图**的真实需求（例如 `sdk-project-impl-extend/req/20260331_月台新增字段.md` 这类存量需求），把"能编译 + diff 正确 + 人工复核"作为闭环验收，而不是"测试通过"。

---

## 二、蓝图目标解析（拆成可对标的能力清单）

按 6 个主能力维 + 3 个跨切面组织：

### 主能力维度
| 维度 | 蓝图的验收点 |
|---|---|
| D1 需求摄取 | 前端提交原始需求；支持文字/截图/原型/附件；初始态【待AI梳理】 |
| D2 需求与方案生成 | Agent 强制检索存量资产，输出结构化需求文档（功能/入参出参/验收标准/关联模块）；输出技术方案（改动范围/DB变更/接口/依赖/兼容/风险）；识别冲突与重复 |
| D3 人机评审 | 产品审核（驳回/修改/通过）、产品+技术联合评审（全票通过）、研发双层评审；三层管控（业务/产品/技术） |
| D4 AI 编码 | 读取仓库规范/公共工具类/统一组件；写业务代码+接口+注释+配套单测；建分支出 PR |
| D5 代码评审质量门 | AI 评审（语法/规范/安全/性能/覆盖率/兼容）→ 研发复核 → 驳回(AI重写更新PR)/通过 |
| D6 测试与发布 | 单元/集成测试自动执行；通过后触发发布；【已闭环】归档全链产物 |

### 跨切面能力
| 能力 | 蓝图要求 |
|---|---|
| C1 资产知识库 | 对接代码仓库、历史需求/方案/架构文档库，强制作为 Agent 输入 |
| C2 权限审核体系 | 业务/产品/技术/研发多角色，各节点配置专属审核人 |
| C3 流程配置中心 | 各环节开关可配（AI 自动能力、人工审核节点） |
| C4 全链路日志归档 | 需求全生命周期数据永久存储，可检索/复盘/统计 |
| C5 流水线调度 | 串联评审→测试→发布 |

---

## 三、现状盘点（事实清单）

### 3.1 已建成（你手里的资产）
| 资产 | 事实 | 证据 |
|---|---|---|
| 领域底座 | `BusinessDomainService.provision()` + `BusinessDomainSeeder`（启动自动 SRM/TMS/WMS 三域）+ `aiworker_business_domain` 表（含 gitRepoUrl/baseBranch/codeKbId/requirementKbId/concurrency/unitPricePerM 字段） | `aiworker-server/src/main/java/com/aiworker/domain/` + `V181__business_domain.sql`（注：包名是 `com.aiworker.domain`，不是早期文档的 `com.aiworker.domain`） |
| 4 类 SRM 员工 | 需求梳理(plan_execute)/方案设计(plan_execute)/AI编码(plan_execute)/代码评审(react) 已配置：workspaceBasePath=D:/repos/srm、AGENTS/SOUL/PROFILE/MEMORY 四记忆文档、claude-code 技能绑定 | `SRM域底座验证记录.md`（员工 id 见 §员工能力矩阵） |
| SRM 代码入库 | D:\repos\srm 三仓（前端 149M + 后端两仓）+ 「SRM-代码资产」知识库 142 个 wiki 页面 | `SRM域底座验证记录.md` |
| 能力实证 | 需求梳理员工直接 `read_file` 读源码（26956 字符）、`execute_code`、`wiki_create_page`，产出"对账业务流"6079 字节结构化梳理（8 状态流转/5 模块/16 API） | `SRM域底座验证记录.md:110-133` |
| ACP 桥 | claude-code/codex/opencode/qwen-code 四内置端点（disabled 默认） | `AcpDelegationService` + `V68__add_acp_endpoints.sql`（本会话已修复本机环境使 claude-code 握手通过） |
| 可复用基础设施 | workflow 7 step mode（含 await_approval）、trigger 6 pattern、teams/任务板（8 状态+并行派发+in_review 门）、审计(aiworker_audit_event)、RBAC 4 角色+全局管理员、wiki、memory、approval(工具守卫/自动放行豁免)、plugin SPI、30+ 内置工具（含 execute_code/文件读写/image/文档渲染） | 平台代码与 docs |
| 需求摄取 | 聊天附件在线预览（pdf/docx/xlsx/html/文本）+ DocumentExtractTool + ImageAnalyzeTool | 平台文档/工具 |

### 3.2 仅设计未实现（按你文档的 Part 分期）
| 项 | 设计出处 | 状态 |
|---|---|---|
| `RequirementEntity` + `DomainScheduler` + 需求状态机（草稿→提交→分析→确认→排队→AI编码→开发中→已完成→已关闭 + 失败待处理） | 需求域改造设计 Part B | ❌ 无 `aiworker_requirement` 表、无实体类 |
| `AgentEntity.businessDomain` 列（员工×业务域二维矩阵） | 需求域改造设计 Part A | ❌ AgentEntity 无该字段 |
| Git tool（branch/rebase/merge/detectConflicts/resolveConflicts） | 改造分析 能力点1 + 需求域改造 Part D | ❌ 无 Git 内置工具 |
| CI/CD tool | 改造分析 能力点2 | ❌ 无 |
| ACP 编码员工异步化（session 复用/流式/去 5min 超时） | 改造分析 能力点3 | ❌ 现同步单次、每次 spawn 新进程 |
| 联合评审组审批（会签） | 改造分析 缺口 | ❌ await_approval 单人 |
| 成本/效率看板、token 按需求聚合 | 需求域改造 Part C | ❌ 现 token 仅按时间/模型 |
| 全链路归档页面（原始需求+AI 文档+方案+PR+评审+测试报告） | 蓝图阶段8 | 🔶 分散在 workflow payload + wiki + 审计，未聚合 |
| 审计 resourceType 扩展（REQUIREMENT/TASK/BUILD/TEST） | 改造分析 | ❌ |

### 3.3 SRM 仓库硬约束（决定 G2/M4 怎么做）
- **存量三仓**：`cloud-srm-project-extend`（二开薄层，69 Java）、`sdk-project-impl-extend`（主体，4725 Java）、`cloud-nsrm-front`（Vue 2.7 + Element(Midea fork) + Vite4 + pnpm）；均在 **dev 分支**，远端 Meicloud GitLab `10.1.3.232`。
- **技术栈**：Java 8 / Spring Boot-Cloud（来自外部 `mideacloud-parent:1.0.9`，仓库内不可见）/ MyBatis-Plus 3.5.3.2 + MEIQI 低代码 QL / Nacos（配置在远端）/ RocketMQ / 达梦 DB / FastJSON / Seata。
- **关键约束**：产品标准代码**不在库内**（`sdk-std-*` 从 meicloud nexus 以 JAR 引入），本仓库只能改 `Ext*`（扩展）与 `Pj*`（二开）薄层 —— Agent 在这仓库"新写模块"远不如"改 Ext 扩展类"可行。
- **新增一个业务功能的落点**：实体/DTO 在 `sdk-project-entity/.../srm/model/<域>/<功能>/{entity,dto,vo}`；逻辑在 `sdk-project-<域>-impl/.../srm/<域>/<功能>/{controller,service,impl,repo,mapper}`，`BaseResult` 返回、`BaseEntity` + MyBatis-Plus 注解实体；跨服务在 `cloud-biz-feign-pj`；SQL 在 `cloud-srm-project-extend/sql/sit/<业务>/`；前端在 `cloud-nsrm-front/ui/src/modules/{buyer|supplier}/<功能>/{api,router,views}/`（async router 自动发现）。
- **无 in-repo CI**；Docker 部署；Nacos 配置远端维护；启动需 ByteCodeDecryptor + jasypt 密钥等 JVM 参数。
- **单测现状**：仓库几乎无现成单测用例；达梦/MEIQI 依赖使其无法在无整栈环境外跑通"单元测试"。

---

## 四、偏差分析（逐阶段对标）

> 图例：✅ 已就绪可直用　🔶 部分就绪/需增强　❌ 缺失/需新建

### 阶段1 业务侧提交原始需求
| 蓝图要求 | 现状 | 差距 |
|---|---|---|
| 文字 | ✅ 聊天/表单 | 无 |
| 截图 | 🔶 DocumentExtractTool+ImageAnalyze 可解析 | 需要"需求附件"作为领域实体的一部分落库 |
| 原型(axure/figma) | ❌ 无解析链路 | 高成本项，MVP 可降级为"原型导出图片+截图+说明" |
| 附件 | 🔶 聊天附件预览(文本/offn) | 需域名化挂载到 RequirementEntity |
| 初始态【待AI梳理】 | 🔶 无需求实体则只能落在 workflow 内部态 | 依赖 G4 |

### 阶段2 需求梳理 Agent
| 蓝图要求 | 现状 | 差距 |
|---|---|---|
| 检索存量代码/历史需求 | ✅ 已验证（wiki_search/read_file 直接读源码） | Agent 已具备；需绑定 codeKbId + requirementKbId 后固化 |
| 补全边界/异常/交互规则 | ✅ 员工 prompt 可承载 | 用 AGENTS.md 固化输出模板 |
| 识别冲突/重复需求 | 🔶 靠语义检索近似 | 在梳理员工 AGENTS.md 加"先检索需求 KB 比对"步骤；正式重复检测可后置 |
| 结构化输出(功能/入出参/验收/关联模块) | ✅ wiki_create_page 沉淀已实证 | 用页面类型模板固化 schema |
| 状态流转【产品待审核】 | 🔶 需需求状态机 | 依赖 G4 |

### 阶段3 产品负责人审核
| 蓝图要求 | 现状 | 差距 |
|---|---|---|
| 驳回/修改/通过 | ✅ await_approval + 审批收件箱 + chat /approve /deny | 需把需求行的 `product_review_status` 与审批结果联动 |
| 通过后触发方案生成 | 🔶 workflow 审批后自动恢复节点 → 下一阶段 | 复用 ApprovalResumeBridge + 工作流编排 |

### 阶段4 方案 Agent
| 蓝图要求 | 现状 | 差距 |
|---|---|---|
| 关联存量架构/组件/历史方案 | ✅ 方案员工已配置，读源码已实证 | 输出模板（改动范围/DB/接口/依赖/兼容/风险）用页面模板固化 |
| 产出结构化方案 | ✅ wiki 页面 | 无 |
| 流转【技术方案待评审】 | 🔶 状态机 | 依赖 G4 |

### 阶段5 产品+技术联合评审 **（G3）**
| 蓝图要求 | 现状 | 差距 |
|---|---|---|
| 双人协同、全票通过 | ❌ await_approval 单人 | **组审批**：要么扩展 await_approval 支持 `approvers` 数组+法定人数，要么串两个审批节点（产品→技术）并记录两票 |
| 驳回/微调 | 🔶 驳回即决策 | 微调=人工改方案内容后再确认，AhUI 审批收件箱可承载 |

### 阶段6 AI 编码 **（G1）**
| 蓝图要求 | 现状 | 差距 |
|---|---|---|
| 读取仓库规范/公共工具/统一组件 | 🔶 靠 MEMORY.md+read_file | 有但脆弱；语义代码索引是长期项 |
| 写业务代码/接口/注释/单测 | 🔶 编码员工已配置 claude-code 技能，可读可写文件 | **未深度验证**；ACP 同步、5 分钟超时、无会话复用 |
| 建分支出 PR | ❌ 无 Git/PR | 平台补 createPr + 分支策略；改码提交尽量交给 ACP 员工原生 git 能力（见 §决策 D1） |

### 阶段7 双层代码评审
| 蓝图要求 | 现状 | 差距 |
|---|---|---|
| AI 评审（语法/规范/安全/性能/覆盖率/兼容） | 🔶 代码评审员工已配置（react），可 git diff + read_file | 结构化输出用 AGENTS 模板；补"diff 获取"入口（Git tool 或 shell） |
| 研发复核、驳回重写更新 PR | 🔶 人工审批门可做 | "AI 根据意见重写"= 二次唤起编码员工更新同一分支（需 ACP 会话延续/复用） |
| 通过放行 | ✅ 审批门 | 无 |

### 阶段8 自动化测试 & 发布 **（G2）**
| 蓝图要求 | 现状 | 差距 |
|---|---|---|
| 单元/集成测试自动执行 | ❌ 无 CI；SRM 栈难跑单测 | 重定义：**编译自检（mvn compile）+ 静态扫描 + 选定模块增量单测**；平台提供 BuildTool |
| 通过后触发发布 | ❌ | SRM 无 in-repo CI；MVP：PR + 人工 merge + 交接单，发布不自动化 |
| 【已闭环】归档全链 | 🔶 分散（workflow payload+wiki+audit） | 聚合页 + 审计扩展（§M2） |

### 跨切面能力
| 能力 | 现状 | 差距 |
|---|---|---|
| C1 资产知识库 | ✅ SRM 代码 KB 142 页 + 需求 KB 建域时创建；语义检索 READY | "**强制**检索"目前是 prompt 约定非硬门禁 → 复用 plan-evidence 门思想/工具守卫做"未检索不放行"（可选强化） |
| C2 权限审核体系 | 🔶 平台 4 角色(owner/admin/member/viewer)+全局管理员 | 需将"业务/产品/技术/研发"映射到平台角色或需求级 approver 名单；同步是平台级粗粒度，无 per-repo 权限 |
| C3 流程配置中心 | ❌ 无需求级"环节开关"页面 | 可用 `aiworker_business_domain` 的 settingsJson 承载开关（低成本）或独立配置表 |
| C4 全链路日志 | ✅ aiworker_audit_event 已有 | 扩展 resourceType（REQUIREMENT/TASK/BUILD/TEST）+ 需求聚合查询 |
| C5 流水线调度 | 🔶 workflow 线性（无 loop/retry/run-now）；teams 任务板可做编排 | MVP 用 workflow+trigger；迭代型回环走"重新唤起员工"而非改引擎 |

### 偏差总结表（按缺口规模排序）
| 缺口 | 规模 | 影响 | 依托 |
|---|---|---|---|
| G1 编码真实性+Git/PR+异步 | 大 | 阶段6/7 成败关键 | ACP + 新建轻量 GitTool(createPr/rebase) + AcpDelegationService 异步化 |
| G2 测试/发布适配 SRM | 大 | 阶段8"测试全部通过"无法原样满足 | 重新定义质量门（编译+静态+增量单测+人工 merge） |
| G4 需求领域实体+调度+看板 | 中 | 状态可控/统计/成本 | 按 Part B~C 落地 |
| G3 会签审批 | 小 | 阶段5 | await_approval 扩展 |
| 附件/截图 intake | 小 | 阶段1 | 先"附件落库到需求"，原型解析后置 |
| 代码语义索引 | 中 | 编码质量 | 后置（M5），MVP 靠 MEMORY+read_file+wiki |

---

## 五、目标定义（分层 + 验收标准）

### T1 核心闭环（SRM 单域，先打穿）
> 目标：一个真实 SRM 需求，从提交 → PR 全程走通，每个环节人工可审、可追溯。
- 验收：在 `D:\repos\srm` 的试新分支 → 提交段实码 → 出 PR 草稿 + 编码/评审两关各有一条审批记录；全链路存在于一个需求记录下。
- 范围：用 G2 的"重定义质量门"（编译通过即可进入评审）。

### T2 质量回路
> 目标：M4 后每个 PR 自动带"编译 + 静态扫描 + 关键单测"报告。
- 验收：BuildTool 对 SRM 任一后端子模块 `mvn -o compile` 通过；静态扫描报告落地为 wiki 页或需求附件；至少 1 个模块有可运行的单测用例作为范本。

### T3 规模化（领域化）
> 目标：需求生命周期可控、并发隔离、成本可见。
- 验收：需求状态机完整流转含失败重试/失败待处理；每需求独立分支并成功 rebase 过一次；看板展示队列/待办/粒度成本对比。

### T4 产品化
> 目标：流程可配、摄取多样、体验完整、权限分层。
- 验收：流程配置中心至少支持"编码/评审/测试环节开关"；附件入需求；多角色评审人配置生效；审计可按需求检索导出。

---

## 六、详细实施计划

### M0 基线整理 + 编码员工打样（≈1 周）
| 项 | 内容 | 成果/验收 |
|---|---|---|
| 0.1 代码归位 | `com/aiworker/domain/` 目前**未提交**（按你要求当时未 commit）；补测试字段（AgentEntity.businessDomain 列 + V182 迁移）一并纳入 git | 提交后可被 git log 追踪 |
| 0.2 编码员工端到端打样 | 选一个小需求（如"月台新增字段"，仓库里现成的 req 文档），让 SRM-AI编码员工在 D:\repos\srm 真实分支改代码、本地提交（不出 PR），用流式接口跑通 | 验证：能编译的 diff + 用时 + 是否触发 5min 超时；记录现形问题 |
| 0.3 快照环境 | 服务器装 JDK8 + Maven + 配置镜像 nexus（meicloud 私仓）可离线编译 | `mvn -o compile` 对目标模块通过 |
| 0.4 ACP 异步化设计 | 定方案：session 复用 + 流式转发 + 取消 + 去 5min 限制（改 `AcpDelegationService`，见 M1） | 设计评审记录 |

### M1 Git 能力 + 编码闭环（≈2 周）
| 项 | 内容 |
|---|---|
| 1.1 轻量 Git Tool（而非完整 Git 客户端） | 新增 `GitTool`：`createBranch` / `status` / `diff` / `commit&push`(走审批) / **`createOrUpdatePr(gitlab)`** / `rebase` / `detectConflicts`。**决策依据**：改码写文件应交给 ACP 员工（Claude Code 原生擅长 git），平台只做编排原子动作与门禁，避免重复造轮子 |
| 1.2 ACP 编码员工异步化 | 重构 `AcpDelegationService`：进程/session 复用（进程驻留、session/new 一次多次 prompt）、流式 `session/update` 透传 SSE、取消/超时策略、每任务独立 cwd |
| 1.3 分支策略落地 | 每需求 `req-<id>` 分支；编码员工 commits 到该分支；rebuild/rebase 为新版本分支；conflict 检测点暴露给评审门 |
| 1.4 需求→PR 单域流水线 | 用 workflow 把阶段1-7 串到"出 PR"，业务/需求梳理/产品审=现关卡 3 个，编码后自动建 PR |
| 验收 | 一个需求端到端到达 PR 草稿；PR 在 SRM GitLab 可见；链路全程有审计 |

### M2 会签审批 + 审计扩展（≈1 周）
| 项 | 内容 |
|---|---|
| 2.1 组审批 | 扩展 `await_approval`：`approvers:[{role,userId}]` + `requiredApprovals`（法定人数）；或先串双节点（产品→技术），两票记录都写审计；`ApprovalResumeBridge` 聚合两票结果 |
| 2.2 审计扩展 | resourceType 增加 REQUIREMENT/TASK/BUILD/TEST；把 payload schema（需求/方案/评审/测试结果）纳入归档查询 |
| 验收 | 阶段5 两票模式可演示；审计可按需求 ID 拉全量 |

### M3 需求领域实体 + 调度（≈2-3 周，Part B→C）
| 项 | 内容 |
|---|---|
| 3.1 RequirementEntity | `aiworker_requirement` 表（V183）+ 实体/mapper/service/controller（字段按设计文档 §字段，含 status/branchName/payloadUri/kbPageIds/cancelReason/estimatedPersonDays/requesterUserId） |
| 3.2 状态机 | 实现 草稿→提交→分析→确认→排队→AI编码→开发中→已完成/已关闭 + 失败(重试1次)→【失败待处理】(重试/转人工)；MVP 不做取消/召回 |
| 3.3 DomainScheduler | 每域 N 并发槽位，轮询【排队】按优先取 N，完成释放；不引入 MQ（沿用你的决策） |
| 3.4 Git 隔离增强 | `req-<id>` 分支 + 串行 rebase + 冲突检测节点（GitTool 上提） |
| 3.5 成本与看板 | token 按需求/run 聚合（`TokenUsageService` 扩展维度）；`unitPricePerM` 折算金额；只读看板页（队列/审核待办/效率对比/闭环趋势） |
| 验收 | 双需求并发在一个域走通；失败重试路径可演示；看板数据正确 |

### M4 构建/测试/静态扫描（≈2-3 周，诚实适配 SRM 栈）
| 项 | 内容 |
|---|---|
| 4.1 BuildTool | `mvn -o compile` 作为编码后自检门；失败自动反馈编码员工修订（回环） |
| 4.2 静态扫描 | 对接 SonarQube（决策：自建或企业已有）Class path 分析；或在未接 Sonar 前用轻量规则检查（import 规范/硬编码/越权模式）作为 MVP 门 |
| 4.3 增量单测范本 | 选 SRM 一个纯逻辑模块（无 DB/MEIQI 依赖）补 5-10 条单测作为范式；**明确不追全仓覆盖率** |
| 4.4 发布交接 | 评审通过 → 人工 merge → 生成交接单（改动清单/回滚点/验收截图）→ 归档；对生产**保持人工发布** |
| 验收 | PR 自动带质量报告（编译/扫描/单测结果可查） |

### M5 产品化增强（按需，≈3-4 周）
| 项 | 内容 |
|---|---|
| 5.1 需求入口页面/能力 | 附件/截图进入需求实体；PDF/Word 解析复用 DocumentExtractTool |
| 5.2 重复/冲突识别强化 | 需求 KB 检索 + 语义比对在梳理员工流程中固化 |
| 5.3 代码语义索引（可选） | 向量化 SRM 仓库（接入现有 KB 管道），替代脆弱的 MEMORY 硬编码 |
| 5.4 流程配置中心 | `aiworker_business_domain.settingsJson` 承环节开关（域名化低成本方案） |
| 验收 | 新增需求带附件可完整流转；T4 目标达成 |

### M6 多域推广（≈1-2 周/域）
- 对 TMS/WMS 各跑一次 `BusinessDomainService.provision`（已支持）→ 复制 SRM 域的 4 员工模板 + KB 映射 + 分支策略 → 按 M1 验收。
- 前置：SRM 域 M1 稳定、M3 调度通用化。

---

## 七、关键决策点（需要你拍板）

| # | 决策 | 选项 | 建议 |
|---|---|---|---|
| D1 | **Git 能力形态** | A. 平台新建完整 Git 工具（branch/commit/push 全托管）；B. 平台只做**createPr + rebase + 门禁**，改码提交交给 ACP 员工原生 git | **B**——Claude Code 的 git 能力成熟，重复实现收益低且易出冲突 |
| D2 | **测试执行环境** | A. AIWorker 服务器装 JDK8+Maven 跑编译/静态；B. 只做语法/静态，真正测试留给整栈环境 | A（编译自检必要），单测做增量范本 |
| D3 | **发布边界** | A. 到 PR+人工 merge 为止；B. 自动化部署到 SIT | A（生产保持人工） |
| D4 | **对"单元测试全覆盖"目标的修正** | 蓝图如此，但 SRM 栈现实不允许 → 接受"编译+静态+增量单测"为质量门 | 接受（否则 M4 无法验收） |
| D5 | **代码语义索引** | MVP 用 MEMORY+read_file+wiki；还是立即上向量索引 | MVP 维持现状，M5 再上 |
| D6 | **组审批实现** | 扩展 await_approval 支持数组 vs 串双节点 | 先串双节点（快），必要时再扩引擎 |
| D7 | **原型/截图解析深度** | MVP 落库+描述，原型解析后置 | 落库优先 |

---

## 八、风险清单

| 风险 | 等级 | 缓解 |
|---|---|---|
| 编码员工真实可用性（最大不确定项，文档自认未深度验证） | 🔴 | M0 打样先行，选小需求验证后再规模化；预留"编码员工降级为方案+人工编码"退路 |
| 5min 同步超时/ACP 进程生命周期 | 🔴 | M1 异步化；流式接口（已验证）+ session 复用 |
| SRM 栈测试不可行 → 质量门失真 | 🟠 | 重定义质量门；编译自检在 M0.3 验证通过为前提 |
| 外部 JAR 依赖（nexus）+ 代码不在库内 | 🟠 | 只有 Ext*/Pj* 可改的约束写进员工 AGENTS/MEMORY；请求打样先用薄层功能 |
| 并发分支冲突（多需求同时改同一文件） | 🟠 | 域并发=1（现配置）+ 串行 rebase + detectConflicts 门 |
| 成本失控（LLM token/编码来回） | 🟠 | unitPricePerM + 看板 + 编码回环上限（如最多 3 轮自愈） |
| ACP 鉴权与网络（本机凭据/代理） | 🟡 | 已修 claude-code；M0.4 定 auth 策略（API key 或本机凭据） |
| 数据安全（核心代码出园区/进第三方 LLM） | 🟡 | 梳理可用的模型路由/私有化端点；敏感操作审批 |
| 需求 KB 质量依赖 wiki 处理质量（429/本地模型） | 🟡 | 模型路由 + 预处理的失败重试机制（已有） |
| 流程接受度（双人评审/自动化 PR 叠加入留） | 🟡 | 关键节点人工可退出手动；M1 以试点需求小步验证 |

---

## 九、依赖与前置条件（执行前必须满足）

1. **GitLab API 凭据**：用于 createPr/merge 的个人访问令牌（SERVICE token，员工上下文中注入，不落库明文）。
2. **Maven 私仓访问**：AIWorker 服务器能解析 meicloud nexus（否则编译自检不可行 → M4 需降级）。
3. **SRM 域参数补全**：`aiworker_business_domain` 中 SRM 行的 `git_repo_url`/`code_kb_id`/`requirement_kb_id` 已核对；`AgentEntity.businessDomain` 列待加（M0.1）。
4. **模型策略**：编码/梳理用哪个模型路由（本地 nemotron 还是外部）；明确 429/流控兜底。

---

## 十、本周（T+0）即可启动的 3 件事

1. **M0.2 编码员工打样**：跑通一个最小 SRM 需求的"真实改码 + 本地 commit + 流式流程"，记录超时/质量/metrics——这是全计划的最大不确定性，先验证。
2. **M0.3 快照环境**：在服务器装 JDK8 + Maven + 配 nexus，对目标模块执行 `mvn -o compile`。
3. **M0.1 代码归位**：`com/aiworker/domain/` 提交 + `AgentEntity.businessDomain` 列迁移设计。

---

_本文档为差距分析与实施计划，细节实现仍以各原始设计文档为准；实施中新发现的偏差（尤其 M0.2 编码打样结果）将回写本文档修订。_
