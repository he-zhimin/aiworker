---
title: AI-Coding 研发闭环（LoopForge 对齐）——从需求到合并的完整操作指南
description: AIWorker 引入的研发闭环能力：代码项目档案、DAG 工作流、运行工作台、需求多仓库交付、质量门禁、成本与 Runner。含从建域到 MR 合并的完整操作案例。
head:
  - - meta
    - name: keywords
      content: AIWorker,研发闭环,LoopForge,代码项目,工作流,需求交付,MR,质量门禁,运行工作台,Runner
---

# AI-Coding 研发闭环（LoopForge 对齐）

这一页把 AIWorker 当前已经落地的「研发闭环」能力串成一条可执行的路：**建业务域 → 配代码项目 → 编排并发布工作流 → 跑一次 → 建需求 → 发起交付 → MR 合并 → 同步完成**。

> 「LoopForge」在这里指一组工程闭环能力基线（代码项目档案、可发布工作流、运行可观测、需求与多仓库交付、质量门禁、成本与远程 Runner）。AIWorker 在此基础上保留了原有的渠道、认证/RBAC、ACP、技能、记忆、审批审计和桌面桥接。

---

## 能力地图

| 能力 | 入口 | 状态 |
|------|------|------|
| 代码项目档案（仓库 / 工具链 / PR 平台） | `设置 → 代码项目` | ✅ UI |
| 工作流编排（画布 + JSON、编译、发布、立即运行） | `设置 → 工作流` | ✅ UI |
| 运行工作台（快照图 / 时间线 / 事件流 / 检查点 / 工作区文件 / 代码变更 / 沙箱终端） | `/runs/{runId}` | ✅ UI |
| 需求与多仓库交付（Issue 导入、发起 MR、同步合并） | `需求` | ✅ UI |
| 质量门禁（命令 / 人工 / MR；执行后 / 发布前） | 每个员工的 REST 接口 | ✅ API |
| 运行成本、评估与建议 | REST 接口 | ✅ API |
| Runner 注册、任务队列、远程节点 | REST 接口 | ✅ API |
| 业务域 + 独立工作区创建 | REST 接口（provision） | ✅ API |

> 工作流、代码项目、需求都按**工作区**隔离。切换工作区后只看得到本工作区的数据——这决定了下面每一步在哪个工作区里操作。

---

## 前置条件

1. **一个能用的模型**：`设置 → 模型` 里至少启用一个供应商（详见 [快速开始](./quickstart)）。
2. **员工**：工作流步骤按 `agentId` 绑定员工。可以先在 `员工` 页建好，或 provision 业务域时自动创建花名册。
3. **PR 访问令牌**：交付阶段需要向 GitHub / GitLab / Gitea 发起 Merge Request。令牌只从环境变量读取，**不要写进代码或数据库**：

   ```bash
   # 优先级从高到低
   export AIWORKER_PR_TOKEN_PROJECT_<项目ID>=<token>
   export AIWORKER_PR_TOKEN_WS_<工作区ID>=<token>
   export AIWORKER_PR_TOKEN=<token>
   ```

4. **后端工作目录正确**：H2 数据库路径是相对 JVM 工作目录解析的。从仓库根目录用 `scripts/start.bat` 启动，避免写到 `aiworker-server/data` 的另一份库。

---

## 完整操作案例：一条 SRM 需求从创建到合并

下面是一条真实跑通过的链路（已脱敏）。把域名、仓库、员工 ID 换成你自己的即可。

### 第 1 步：建业务域（同时建独立工作区）

业务域创建目前只有 REST 入口。它会：创建工作区、两个知识库、花名册员工；传了 `gitRepoUrl` 时还会建一个默认代码项目。

```bash
curl -X POST "http://localhost:18088/api/v1/business-domains/provision" \
  -H "Authorization: Bearer $AIWORKER_TOKEN" \
  -H "Content-Type: application/json" \
  -d '{
    "name": "SRM",
    "slug": "srm",
    "description": "供应商管理域",
    "gitRepoUrl": "https://gitlab.example.com/group/srm.git",
    "baseBranch": "main",
    "concurrency": 2,
    "unitPricePerM": 0
  }'
```

返回里记下 `id`（业务域）和 `workspaceId`（独立工作区）。**之后所有操作都要带 `X-Workspace-Id: <workspaceId>`。**

> 不传 `agents` 时使用 `aiworker.business-domain.agents` 的默认花名册；传 `agents` 数组则只创建你列出的角色。

### 第 2 步：配置代码项目

进入 `设置 → 代码项目`（先切到第 1 步创建的工作区），选中业务域后新建或编辑项目。关键字段：

| 字段 | 说明 | 示例 |
|------|------|------|
| `name` / `slug` | 展示名 / 唯一标识 | `SRM 主仓` / `srm-main` |
| `repoUrl` / `vcs` / `defaultBranch` | 克隆地址、版本库类型、默认分支 | `https://gitlab.example.com/group/srm.git` / `git` / `main` |
| `provider` | PR 平台 | `gitlab` / `github` / `gitea` |
| `providerApiBase` | **平台根地址**（不是完整 API 路径） | `https://gitlab.example.com` |
| `providerProjectRef` | GitLab 用数字 project id 或 `group/repo`；GitHub/Gitea 用 `owner/repo` | `group/srm` |
| `buildSystem` / `buildCommand` / `testCommand` | 沙箱内构建与测试命令 | `maven` / `mvn -q -DskipTests package` / `mvn test` |
| `timeoutSecs` | 单次命令超时 | `1800` |

> `providerApiBase` 填根地址即可。GitLab 提供方会在其后拼 `/api/v4/projects/<urlencoded ref>/merge_requests`，填成 `/api/v4` 会得到重复路径。

### 第 3 步：编排工作流

进入 `设置 → 工作流` → `+ 新建工作流`，填名称（建议 kebab-case）和描述。然后在画布或 `JSON 编辑` 里写步骤。一个四步顺序流程：

```json
{
  "schemaVersion": "1.0",
  "inputs": [{ "name": "requirement", "type": "text" }],
  "steps": [
    {
      "name": "requirement_analysis",
      "agentName": "SRM-需求梳理员工",
      "agentId": "<requirement-analyst-agent-id>",
      "mode": { "type": "sequential" },
      "timeoutSecs": 900,
      "promptTemplate": "把下面的需求整理为结构化需求说明（背景、范围、验收标准、风险）：\n\n{{ inputs.requirement }}",
      "outputVar": "requirement_spec",
      "outputContentType": "text"
    },
    {
      "name": "solution_design",
      "agentName": "SRM-方案设计员工",
      "agentId": "<solution-designer-agent-id>",
      "mode": { "type": "sequential" },
      "timeoutSecs": 900,
      "promptTemplate": "基于需求说明输出技术方案（改动点、接口、测试、回滚）：\n\n{{ outputs.requirement_spec }}",
      "outputVar": "design_doc",
      "outputContentType": "text"
    },
    {
      "name": "implementation",
      "agentName": "SRM-AI编码员工",
      "agentId": "<ai-coder-agent-id>",
      "mode": { "type": "sequential" },
      "timeoutSecs": 900,
      "promptTemplate": "根据需求与方案输出编码交付物（文件清单、关键改动、自测要点）：\n\n{{ outputs.requirement_spec }}\n\n{{ outputs.design_doc }}",
      "outputVar": "implementation",
      "outputContentType": "text"
    },
    {
      "name": "code_review",
      "agentName": "SRM-代码评审员工",
      "agentId": "<code-reviewer-agent-id>",
      "mode": { "type": "sequential" },
      "timeoutSecs": 900,
      "promptTemplate": "评审编码交付物，输出问题清单与是否可合入结论：\n\n{{ outputs.implementation }}",
      "outputVar": "review_report",
      "outputContentType": "text"
    }
  ]
}
```

写 JSON 时记住三条硬规则：

1. **`agentId` 用字符串**——Snowflake ID 超过 JS 安全整数范围，写成数字会在前端丢精度。
2. **`step.name` 和 `outputVar` 用 snake_case**——它们会进入 Pebble 表达式，连字符会被当成减号。
3. **引用上游产出只能写 `{{ outputs.<outputVar> }}`**，不要写 step 名；`text` 类型不能取子字段，需要字段就设 `outputContentType: "json"` 并让提示词要求严格 JSON。

### 第 4 步：编译 → 发布 → 立即运行

1. 点 `编译`：只校验，不写版本；诊断会指到具体 step 与字段。
2. 点 `发布`：生成不可变 revision，并把 `latest_revision_id` 指过去。
3. 点 `立即运行`：输入 `requirement` 的文本，跑一次真实执行。

等价的 API：

```bash
# 编译
curl -X POST "http://localhost:18088/api/v1/workflows/<workflowId>/compile" \
  -H "Authorization: Bearer $AIWORKER_TOKEN" -H "X-Workspace-Id: <workspaceId>"

# 发布
curl -X POST "http://localhost:18088/api/v1/workflows/<workflowId>/publish" \
  -H "Authorization: Bearer $AIWORKER_TOKEN" -H "X-Workspace-Id: <workspaceId>" \
  -H "Content-Type: application/json" -d '{"note":"initial publish"}'

# 立即运行（userId 记入 triggered_by = manual:<userId>）
curl -X POST "http://localhost:18088/api/v1/workflows/<workflowId>/runs?userId=1" \
  -H "Authorization: Bearer $AIWORKER_TOKEN" -H "X-Workspace-Id: <workspaceId>" \
  -H "Content-Type: application/json" \
  -d '{"inputs":{"requirement":"给采购单增加按供应商汇总的导出功能"}}'
```

> `立即运行` 必须先发布；未发布时按钮禁用并提示「先发布一次，才能立即运行。」

### 第 5 步：在运行工作台看证据

运行开始后，从工作流页的 `运行 (n)` 列表点进 `/runs/{runId}`。这里只读展示：

- **快照图**：本次运行使用的 DAG 快照
- **时间线 / 事件流**：节点开始、完成、门禁、暂停等事件
- **检查点**：可创建/恢复的运行快照
- **工作区文件**：本次 run 的产物目录
- **代码变更**：工作区里的 Git 状态与 diff
- **沙箱终端**：管理员可在运行沙箱里执行命令（受信任等级限制）

### 第 6 步：建需求并绑定项目与工作流

进入 `需求` → `新建需求`，填标题/描述，在可选下拉里选择**代码项目**和**工作流**。

> 下拉只列出**当前工作区**所属业务域下的代码项目。默认工作区看不到其他工作区的项目，这是隔离而不是 bug。

需求也可以从 Issue 导入：`导入 Issue`（GitHub/GitLab issue，幂等导入）。

### 第 7 步：发起交付（生成 MR）

打开需求详情 → `发起交付`，填写：

| 字段 | 说明 |
|------|------|
| 项目 ID | 代码项目 ID（工作区内的项目） |
| 源分支 | 已完成改动的分支，例如 `feature/srm-export` |
| 目标分支 | 合入分支，例如 `main` 或临时验证分支 |
| 标题 / 描述 | MR 标题与说明 |
| 工作流运行 ID（可选） | 关联本次运行的输出，便于追溯 |

提交后，后端按项目配置的 provider 发起 MR，并把 delivery 行落库。列表会显示 MR 编号与链接。

> 第一次演练建议把目标分支设为一个一次性分支（如 `aiworker-e2e-target-<日期>`），确认链路后再对 `main` 操作。

### 第 8 步：合并后同步

在需求详情点 `同步`：后端逐个查询 delivery 的 MR 状态，返回 `{total, merged, failed, requirementStatus}`。全部合并后需求状态从 `delivering` 变为 `completed`。

### 第 9 步（可选）：给员工加质量门禁

门禁按员工定义，工作流跑到该员工的步骤时按阶段自动评估：

```bash
curl -X POST "http://localhost:18088/api/v1/agents/<agentId>/quality-gates" \
  -H "Authorization: Bearer $AIWORKER_TOKEN" -H "X-Workspace-Id: <workspaceId>" \
  -H "Content-Type: application/json" \
  -d '{
    "name": "unit-tests",
    "mode": "command",
    "stage": "after_execution",
    "onFailure": "reject",
    "executionScope": "run",
    "command": "mvn -q test",
    "timeoutSecs": 600,
    "enabled": true,
    "sortOrder": 10
  }'
```

| 字段 | 可选值 | 含义 |
|------|--------|------|
| `mode` | `command` / `manual` / `mr` | 命令门禁 / 人工确认 / 等 MR 状态 |
| `stage` | `after_execution` / `before_publish` | 步骤执行后 / 发布前 |
| `onFailure` | `loop` / `reject` / `fail` / `human` | 失败后的处理策略 |
| `executionScope` | `run` / `repositories` | 在 run 工作区或仓库目录执行 |

`command` 门禁在沙箱里执行；沙箱不可用时按失败处理（fail-closed），不会静默放行。

### 第 10 步（可选）：成本与远程执行

- 运行成本、评估与建议通过 REST 接口查询（`/api/v1` 下的 cost / evaluation 相关端点），用于按运行、员工、工作区做报表。
- Runner 注册与远程节点用于把执行放到独立机器：Runner 通过协议接口注册、领取任务、回报结果；DAG 里的远程节点负责下发与取消。

---

## 常见坑

| 现象 | 原因 | 处理 |
|------|------|------|
| 需求弹窗里代码项目下拉为空 | 当前工作区没有业务域/项目 | 切到项目所属工作区，或先 provision |
| 编译报 `acl.agent_not_resolvable` | `agentId` 数字丢精度，或员工跨工作区 | `agentId` 改字符串；确认员工在当前工作区 |
| 编译报 `graph.parse_failed` | `mode` / `errorMode` 写成了字符串 | `mode` 必须是对象，如 `{"type":"sequential"}` |
| 发布后 `立即运行` 仍不可点 | 没有发布 revision | 先 `发布`，发布成功后再运行 |
| 发起交付 401/403 | PR Token 未配置或权限不足 | 设置 `AIWORKER_PR_TOKEN*`；GitLab 用项目级/组级 token |
| MR 404 | `providerProjectRef` 或 `providerApiBase` 配错 | GitLab ref 用数字 id 或 `group/repo`；apiBase 填根地址 |
| 同步一直 `delivering` | MR 尚未合并 | 合并后再点 `同步` |
| 主分支被误改 | 直接以 `main` 为目标分支演练 | 用一次性目标分支先验证 |

---

## API 速查

| 能力 | 方法 | 路径 |
|------|------|------|
| 建业务域 + 工作区 | `POST` | `/api/v1/business-domains/provision` |
| 代码项目列表 | `GET` | `/api/v1/code-projects?businessDomainId=` |
| 代码项目新建/更新 | `POST` / `PUT` | `/api/v1/code-projects` / `/api/v1/code-projects/{id}` |
| 工作流 CRUD | `GET/POST/PUT/DELETE` | `/api/v1/workflows` |
| 保存草稿 / 编译 / 发布 | `PUT` / `POST` / `POST` | `/api/v1/workflows/{id}/draft` · `/compile` · `/publish` |
| 立即运行 | `POST` | `/api/v1/workflows/{id}/runs?userId=` |
| 运行工作台数据 | `GET` | `/api/v1/workflows/runs/{runId}` 及子资源 |
| 需求 CRUD | `GET/POST` | `/api/v1/requirements` |
| 发起交付 / 同步 | `POST` / `POST` | `/api/v1/requirements/{id}/deliveries` · `/deliveries/sync` |
| 员工质量门禁 | `GET/POST/PUT/DELETE` | `/api/v1/agents/{agentId}/quality-gates` |

所有接口都要带 `Authorization` 与 `X-Workspace-Id`（缺省时回落默认工作区，但跨工作区访问一律按 not-found 处理）。

---

## 相关链接

- [工作流（Workflow）](./workflow) —— DSL、Pebble 表达式、编译规则
- [触发器（Triggers）](./triggers) —— 定时/事件驱动工作流
- [数字员工](./agents) —— 工作流步骤绑定的执行者
- [安全与审批](./security) —— 审批、凭据与审计
- [控制台 UI](./console) —— 每个页面对应的 API
