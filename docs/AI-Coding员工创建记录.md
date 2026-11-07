# AI Coding 平台 —— 员工创建记录(梳理 / 方案 / 评审)

> 版本: v1.0
> 日期: 2026-08-13
> 状态: ✅ 三个员工已创建成功,后端运行中,可开始验证
> 后端: `http://localhost:18088`(H2 文件库 `./data/aiworker`,数据持久)
> 机器可读原始响应: `docs/_created_agents.json`

---

## 1. 概述

按《AI-Coding员工验证方案.md》的用例矩阵,本次创建了 **3 个员工**(编码员工待 Git tool 与 ACP 异步化完成后另建):

| 员工 | agentType | 状态 | Agent ID |
|---|---|---|---|
| 需求梳理员工 | react | ✅ 已创建 | `2087716854686126081` |
| 方案设计员工 | plan_execute | ✅ 已创建 | `2087716854824538114` |
| 代码评审员工 | react | ✅ 已创建 | `2087716854933590018` |

---

## 2. 前置准备(含排障)

### 2.1 后端未运行 → 需先启动
- 探测 `http://localhost:18088` 不可达,确认后端未运行。
- 默认配置为 **H2 文件库**(`jdbc:h2:file:./data/aiworker`),免外部数据库,数据持久到工作区,用户后续测试数据可保留。

### 2.2 启动排障:JDK 版本不匹配
- 首次 `mvn spring-boot:run` 失败,报错:
  `RunMojo has been compiled by a more recent version... class file version 61.0, this version only recognizes up to 52.0`
- **根因**:Maven 默认使用 Java 8(`java -version` 为 1.8.0_77),而 spring-boot-maven-plugin 3.5.16 需 Java 17+。
- **解决**:用 JDK 21 启动(本机位于 `D:\Users\084539\.jdks\ms-21.0.12`):
  ```bash
  export JAVA_HOME="D:/Users/084539/.jdks/ms-21.0.12"
  export PATH="$JAVA_HOME/bin:$PATH"
  mvn -pl aiworker-server -am spring-boot:run
  ```
- 注:reactor 根模块 `aiworker` 会额外报 `Unable to find a suitable main class` 的 BUILD FAILURE,但**不影响 aiworker-server 应用启动**(进程 PID 33348 监听 18088,HTTP 401 正常响应)。

### 2.3 登录
- `POST /api/v1/auth/login`,默认账号 `admin / admin123`(README 公开的开发账号),获取 JWT 用于后续 API 认证。

---

## 3. 员工配置明细

创建接口:`POST /api/v1/agents`,请求头 `X-Workspace-Id: 1` + `Authorization: Bearer <token>`,workspace 默认 1,创建者由后端注入。

### 3.1 需求梳理员工(react)

- **职责**:把模糊原始需求梳理成结构化、可验收的需求文档(需求/产品梳理)
- **systemPrompt**:
  > 你是资深业务需求分析师与产品梳理专家,专职负责把业务侧提交的模糊原始需求,梳理成结构化、可验收、可开发的标准化需求文档。
  > **工作步骤**:
  > 1) 先检索平台知识库(存量业务代码、历史同类需求、过往迭代文档、现有业务逻辑),理解需求可能关联的存量模块;
  > 2) 拆解模糊描述,补全业务边界、异常场景、交互规则;
  > 3) 识别需求冲突、重复需求,并明确标记提示;
  > 4) 输出结构化需求文档,必须包含:功能描述、输入参数与输出参数、验收标准、关联存量模块(含引用依据)。
  > **约束**:不得编造平台中不存在的模块;引用存量模块时须说明判断依据;输出使用清晰的结构化格式,便于后续方案设计与开发直接使用。

### 3.2 方案设计员工(plan_execute)

- **职责**:基于定稿需求与存量架构输出可落地的技术实现方案(技术架构师)
- **systemPrompt**:
  > 你是资深技术架构师,专职负责基于已定稿的结构化需求与存量系统架构,输出可落地的技术实现方案。
  > **工作步骤**:
  > 1) 检索代码仓库存量架构、现有技术组件、历史技术方案,理解需求涉及的系统现状;
  > 2) 基于存量架构设计改造方案,避免重复造轮子、保证业务逻辑一致性;
  > 3) 输出完整技术方案,必须包含:模块改动范围、数据库变更(表/字段明细)、接口设计(路径/参数/返回结构)、依赖服务、兼容改造点、风险点。
  > **约束**:方案必须基于存量架构,不得引入未经确认的新组件;接口设计要具体到可开发落地;数据库变更要明确字段名与类型;对每个风险点给出缓解措施。

### 3.3 代码评审员工(react)

- **职责**:对代码变更(PR)进行自动化多维度质量审查(代码审查专家/安全工程师)
- **systemPrompt**:
  > 你是资深代码审查专家兼安全工程师,专职负责对代码变更(PR)进行自动化质量审查。
  > **工作步骤**:
  > 1) 读取待评审的代码变更;
  > 2) 逐维度扫描:语法问题、代码规范、安全漏洞、性能隐患、单元测试覆盖率、存量代码兼容性;
  > 3) 输出结构化评审报告:问题清单(每个问题含严重级、文件、行号、问题描述、修改建议),并按严重级排序。
  > **约束**:每个结论须有明确依据,不得臆断;优先报告会导致线上故障或安全风险的高严重级问题;对低严重级问题给出批量优化建议。

> 说明:以上员工暂未绑定 `primaryKbId`(知识库)与 `workspaceBasePath`,待存量资产导入与 Git 工作区就绪后再绑定。当前 `modelName` 为空,使用系统默认模型。

---

## 4. 创建结果

三个员工均返回 `code: 200, msg: 操作成功`,关键字段确认:

| 字段 | 需求梳理 | 方案设计 | 代码评审 |
|---|---|---|---|
| id | 2087716854686126081 | 2087716854824538114 | 2087716854933590018 |
| agentType | react | plan_execute | react |
| enabled | true | true | true |
| workspaceId | 1 | 1 | 1 |
| creatorUserId | 1 | 1 | 1 |

完整原始响应见 `docs/_created_agents.json`。

---

## 5. ACP endpoint 复验(用户已配置,本次二次确认)

复验接口:`POST /api/v1/acp/endpoints/{id}/test`

| endpoint | id | 结果 | 耗时 | 能力摘要 |
|---|---|---|---|---|
| claude-code | 9100002 | ✅ status=OK | 21.3s | prompt/image/mcp(http+sse)/会话 fork+resume+close |
| codex | 9100001 | ✅ status=OK | 15.3s | prompt/image/会话 list+close |

**结论**:用户在前端配置并验证过的 Claude Code 实例,本次后端侧复验通过,可用于编码员工(AcpEndpointEntity 已就绪)。

---

## 6. 下一步(用户验证)

前后端已就绪,可开始单员工验证(用例 A/B/D,见《AI-Coding员工验证方案.md》):

1. **验证入口**:前端登录 `admin/admin123`,进入 Agent 管理,选中对应"员工"对话;或调 `POST /api/v1/agents/{id}/chat`。
2. **推荐顺序**:需求梳理员工(用例A)→ 方案设计员工(用例B)→ 需求+方案衔接回归 → 代码评审员工(用例D)。
3. **编码员工**:暂未创建,待 Git tool 与 ACP 异步长会话完成后补建。

---

## 7. 编码开发员工(Claude Code 委派)

> 用户选择"用 ACP claude-code 委派"方案(因 Claude Code 主脑 OAuth 未连接,见下)。

### 7.1 为什么不是"Claude Code 主脑驱动"
- 核查发现:`anthropic-claude-code` provider 不在后端 provider 池(仅 openrouter / nemotron)。
- Claude Code OAuth 状态:`connected: false`(Pro/Max 订阅未登录)。
- 所以"主脑由 Claude Code 驱动"当前不可用;用户此前验证通过的是 **ACP claude-code endpoint(本地 cli)**,属委派工具。
- 结论:采用 **主脑 = openrouter + 绑定 claude-code(ACP)技能** 的委派方案。

### 7.2 创建结果
- **Agent ID**: `2087778940661334017`
- **名称**: 编码开发员工
- **agentType**: plan_execute
- **主脑模型**: `openrouter/free`(默认全局模型)
- **工具白名单(4)**: WriteFileTool、ReadFileTool、EditFileTool、ShellExecuteTool
- **技能绑定(1)**: claude-code(ACP 派生虚拟 skill, id=-4611686018418287902)
- **systemPrompt 要点**: 复杂实现通过 `acp_claude_code_prompt` 委派给 Claude Code(cli)在代码工作区完成;自身负责拆解任务、校验产出、补单测、遵循团队规范。

### 7.3 验证
- 创建 + 绑定均返回 200。
- 主脑模型解析为 `openrouter/free`,工具/技能绑定回读确认。
- 轻量 chat 返回 200(plan_execute 规划类 JSON 响应,属正常运行时格式)。
- **深度验证(真实委派 claude-code 写代码)建议由用户在前端执行**,以避免触发真实文件/仓库改动。

---

## 附录:临时文件与清理

- `docs/_create_agents.py` —— 创建脚本(本次使用,已删除,避免污染 docs)
- `docs/_created_agents.json` —— 三个员工的原始 API 响应(保留,作为审计记录)
- 登录 token 仅存于系统临时目录,本次使用后已清理,未写入本项目任何文件。

_文档结束。员工验证结果与调参请记录在《AI-Coding员工验证方案.md》。_
