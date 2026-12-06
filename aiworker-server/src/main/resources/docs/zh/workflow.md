# 工作流（Workflow）

::: tip 当前状态
工作流现在有**画布编辑器**和**运行工作台**：v2 图（边、节点类型、重试/返工）可以可视化编辑、编译、发布，并**立即运行**；每次运行都能在 `/runs/{runId}` 回放。

想看从需求到合并的完整闭环（代码项目、交付 MR、质量门禁、成本、Runner），请读 **[AI-Coding 研发闭环](./loopforge)**。
:::

**工作流是什么**：把多个数字员工 + 系统操作（审批 / 渠道分发 / 写记忆）编排成一条业务流程。每一步可以被前一步的输出条件控制，可以并行扇出，可以等待人工审批，可以把结果写进员工的 MEMORY.md。v2 图还支持显式边和更丰富的节点类型。

**工作流不是什么**：
- 不是 ReAct / Plan-and-Execute 的替代品——单 agent 的多轮推理仍然在那两条引擎里
- 不是 30+ 节点的 Dify-style 编排——线性 step 数组仍是默认写法：**一个 mode 字段表达控制流**

::: warning 版本范围
两种图格式都支持：**v1**（`schemaVersion: "1.0"`，线性 step 数组）和 **v2**（`schemaVersion: "2.0"`，steps + edges + nodeKind）。`loop` / `invoke_skill` 仍未提供；重试类需求用 v2 的 `maxAttempts` / `reworkPolicy`。
:::

---

## 一分钟看懂

```json
{
  "schemaVersion": "1.0",
  "inputs": [
    { "name": "customer", "type": "json" }
  ],
  "steps": [
    {
      "name": "enrich",
      "agentName": "data-analyst",
      "promptTemplate": "Enrich and return strict JSON: {{ inputs.customer | toJson }}",
      "mode": { "type": "sequential" },
      "outputVar": "enriched",
      "outputContentType": "json"
    },
    {
      "name": "vip-route",
      "agentName": "enterprise-sales",
      "promptTemplate": "VIP onboarding for {{ outputs.enriched.name }}",
      "mode": {
        "type": "conditional",
        "expression": "{{ outputs.enriched.tier == 'enterprise' }}"
      }
    },
    {
      "name": "notify-feishu",
      "agentName": "ops-bot",
      "promptTemplate": "Notify feishu: {{ outputs.enriched }}",
      "mode": { "type": "fan_out" }
    },
    {
      "name": "notify-email",
      "agentName": "ops-bot",
      "promptTemplate": "Notify email: {{ outputs.enriched }}",
      "mode": { "type": "fan_out" }
    },
    {
      "name": "wait-acks",
      "mode": { "type": "collect" }
    },
    {
      "name": "record",
      "promptTemplate": "Onboarded {{ inputs.customer.name }}",
      "mode": {
        "type": "write_memory",
        "employeeId": "{{ outputs.enriched.assignedEmployeeId }}",
        "file": "MEMORY.md",
        "mergeStrategy": "append"
      }
    }
  ]
}
```

读法：
1. `enrich` 让数据员工把客户信息结构化为 JSON
2. 如果客户层级是 `enterprise`，让企业销售员工跑 VIP onboarding
3. 同时（fan_out）扇出到飞书通知 + 邮件通知 step
4. `collect` 等两个通知都返回再继续
5. 把结果追加写到员工的 `MEMORY.md`

---

## 核心概念

### v2 图：边与节点类型

`schemaVersion: "2.0"` 保留 step 结构，再加一层图能力：

| 字段 | 含义 |
|---|---|
| `edges[]` | `{ from, to, type }`，type 为 `success` / `failure` / `conditional` |
| `nodeKind` | `AGENT` / `TEAM` / `SCRIPT` / `APPROVAL` / `SOP` / `REMOTE` |
| `maxAttempts` / `maxReworks` / `reworkPolicy` | 单节点的重试与返工上限 |
| `artifactContract` | 节点必须产出的约定，运行时校验 |

画布新增节点时可选 **顺序 / 扇出 / 汇聚 / 条件 / 等待审批 / 分发渠道 / 写入记忆**，并可在布局与 JSON 编辑之间切换。

### Step 七种 mode（v1）

| Mode | 行为 | 必填字段 | 关键语义 |
|---|---|---|---|
| `sequential` | 顺序执行；上一步 output → `{{input}}` | — | 默认 mode |
| `fan_out` | 与连续后续 fan_out 并行；都收到同一 `{{input}}` | — | 边界由编译期检测：从此 step 开始，遇到第一个非 fan_out / 非 collect 的 step 即停 |
| `collect` | 把前面**最近一组** fan_out 的输出按 `\n\n---\n\n` 拼接为 `{{input}}` | — | 前面必须存在至少 2 个连续 fan_out；编译期校验 |
| `conditional` | Pebble 表达式 true 才执行 | `expression` | false 时跳过；`{{input}}` 不变（保留上一步） |
| `await_approval` | 暂停 run，发审批 | `approvalKind`、`approverChannels[]` | resume 后继续下一步；超时按 workspace 政策处理 |
| `dispatch_channel` | 把 `{{input}}` 多渠道分发 | `channels[]` | 单渠道失败按 errorMode 处理 |
| `write_memory` | 写员工记忆文件 | `employeeId`、`file`、`mergeStrategy` | 4 种策略：`append` / `replace_section` / `upsert_kv` / `overwrite` |

> **仍未提供**：`loop`（迭代 N 次或对数组逐项处理）、`invoke_skill`（直接调用 skill 不经过员工）。v2 图通过 `maxAttempts` / `reworkPolicy` 覆盖重试与返工。

> **`await_approval` 的渠道通知（1.7.0 起真正生效）**：`approverChannels[]` 的每个元素是
> - `"channelType"`（如 `"web"`）—— **不主动推送**，运营到管理端 resolve；
> - `"channelType:targetId"`（如 `"feishu:oc_xxx"`、`"wecom:xxx"`）—— **推送审批通知**到该目标（飞书/企微群）。
>
> 审批通过后工作流**从暂停步骤自动恢复**（resolve→resume 桥接）。飞书/企微群里可**直接点卡片按钮批准/拒绝**完成 resolve。详见[安全与审批](./security)。

### 表达式：Pebble 子集

工作流**不**用全功能模板引擎——它支持的是 Kestra 同款 Pebble 子集，只够做条件判断和变量引用，不能跑代码。

| 类别 | 语法 |
|---|---|
| 变量引用 | `inputs.X` / `outputs.varname.field` / `vars.X` / `now` / `flow.id` |
| 操作符 | `==` `!=` `<` `<=` `>` `>=` `and` `or` `not` `+` `-` |
| 内建过滤器 | `length` / `lower` / `upper` / `default('x')` / `toJson` / `fromJson` / `date(format)` |
| JSONPath | `\| jq('.field.subfield')` |
| 字符串测试 | `\| contains('x')` / `\| startsWith('x')` / `\| matches('regex')` |

**不支持**（编译期拒）：
- 自定义函数 / 宏定义
- include / extends
- 文件 I/O / 网络 I/O
- 任何副作用操作

### 输出类型：text vs json

每一步的 `outputContentType` 决定下游怎么访问它：

| outputContentType | 默认 | Pebble 访问规则 |
|---|---|---|
| `text` | ✅ | `outputs.X` 是字符串；`outputs.X.field` **编译期错**；`\| jq(...)` **运行时错** |
| `json` | — | 运行时 `JSON.parse` 解析；失败按 `errorMode` 处理；字段访问 / `jq(...)` 合法 |

**Agent step 默认 `outputContentType=text`**——LLM 自然语言输出本来就不是 JSON。要做条件分支或字段访问，必须：
1. 在 `promptTemplate` 里**明确**让 LLM 输出严格 JSON（"return strict JSON: {...}"）
2. 把这一步的 `outputContentType` 设为 `json`

### 编译期非法组合（发布时拒）

| 组合 | 拒原因 |
|---|---|
| 连续多个 `fan_out` 后没 `collect` | `{{input}}` 进入下一步歧义 |
| `collect` 没有前置 `fan_out` | 没东西可 collect |
| `fan_out` 组里混入 `await_approval` | 多审批并发同时触发，没法聚合 |
| `agentName` 指向员工不存在 / 已禁用 / 跨 workspace | ACL 失败 |
| Pebble 表达式引用未声明的变量 | 编译期 |
| `outputs.X.field` 但 step X 是 `text` 类型 | 编译期类型错 |
| `dispatch_channel` 引用的 channel 不在 workspace allowlist | ACL |
| `write_memory` 引用的 employeeId 跨 workspace | ACL |
| step 数 > 200（默认上限） | 防失控配置 |

发布时跑 `WorkflowCompiler.validate(graphJson) → List<CompileError>`，每个错误指到 step name + 字段路径，UI 上 Monaco 编辑器直接标红。

---

## 在 UI 里用工作流

### 入口

`设置 → 工作流`（路由 `/settings/workflows`）→ 列表 → 点 **+ 新建**。

::: tip
新装的实例工作流列表是空的——没有内置业务模板，需要自己编排，或用自然语言草稿生成器出第一稿。
:::

### 编辑器：画布 + JSON

- **画布**：新增节点（顺序 / 扇出 / 汇聚 / 条件 / 等待审批 / 分发渠道 / 写入记忆），可切换布局与 JSON 编辑
- **JSON**：schema 校验 + 自动补全 + Pebble 表达式静态检查
- **模板下拉**：从 `GET /api/v1/workflows/draft/templates` 拉的内置骨架
- **预编译**：`POST /api/v1/workflows/{id}/compile` 拿 compile diagnostics，**不写 revision、不真跑**
- **发布**：跑编译 → ACL 校验 → 写一个新的 `aiworker_workflow_revision` 行（整数版本号 +1）
- **立即运行**：发布后有 revision 才能点，真实启动一次运行并打开工作台

### 自然语言 → 工作流草稿

`POST /api/v1/workflows/draft/generate` 接受一段自然语言描述（"我要一条客户工单分流流程，飞书入口，按客户层级路由 enterprise / pro / standard 分别走不同处理人"），让一个内置 agent 生成对应 graph_json，并**立即编译返回**——附带 compile diagnostics。

适用场景：
- 不熟 JSON DSL 的用户先生成一稿可发布的草稿，再去 Monaco 里调
- 老 SOP 文档批量灌进生成器，快速得到候选工作流模板
- 客户共建时，把"做完这件事我希望它如何运转"的口语描述快速可视化

返回结构：
```json
{
  "graphJson": "...",          // 可直接 PUT 进 draft 的 JSON
  "compileErrors": [...],      // 同 /compile 一致的诊断
  "modelUsed": "qwen-plus",
  "tokenUsage": { ... }
}
```

::: tip 不替代 Monaco 编辑
生成器**不会**直接发布——它只生成草稿（`saveDraft`），仍要走人工审阅 → 编译 → 发布。生成的 JSON 会带编译错误也不奇怪，作者修完再发布。
:::

### 运行工作台

每条 run 都持久化为 `aiworker_workflow_run` + `aiworker_workflow_run_step`，并可在 `/runs/{runId}` 回放：

- **快照图** —— 运行时的图结构
- **时间线 / 事件流** —— 每步开始、结束、耗时、token 消耗
- **检查点** —— 可恢复的运行状态
- **工作区文件** —— 本次运行产出的文件
- **代码变更** —— SCM diff，带仓库上下文
- **沙箱终端**（管理员）—— 进入执行沙箱排查

### 触发方式

一条 run 有三种启动方式：**立即运行**（手动，`POST /{id}/runs`）、[触发器](./triggers.md)、`await_approval` 恢复。

::: tip 1.4.0：触发器现在在调度中心里
v1.4.0 起，**定时任务**和**触发器**合并为单个**调度中心**页面（`设置 → 调度中心`，路由 `/settings/scheduler`），分**计划任务 / 事件触发器 / 运行历史**三个 tab。要给工作流挂触发器，去调度中心的**事件触发器** tab 新建一条 `target_type=workflow` 的规则。详见 [触发器](./triggers.md)。
:::

---

## API 参考

所有 endpoint 都在 `/api/v1/workflows/` 下，请求要带 `X-Workspace-Id` header。

### CRUD

| 方法 | 路径 | 说明 |
|---|---|---|
| `GET` | `/api/v1/workflows` | 列出当前 workspace 的所有工作流 |
| `POST` | `/api/v1/workflows` | 新建工作流（草稿初始为空） |
| `GET` | `/api/v1/workflows/{id}` | 获取工作流元信息 + 内联草稿 |
| `PUT` | `/api/v1/workflows/{id}` | 更新工作流元数据（name / description / enabled） |
| `PUT` | `/api/v1/workflows/{id}/draft` | 保存内联草稿 graph_json（不编译） |
| `DELETE` | `/api/v1/workflows/{id}` | 软删工作流 |

### 编译 / 发布 / 运行

| 方法 | 路径 | 说明 |
|---|---|---|
| `POST` | `/api/v1/workflows/{id}/compile` | 编译当前草稿，返回 compile diagnostics，**不写 revision** |
| `POST` | `/api/v1/workflows/{id}/publish` | 编译 + 写新 revision；自动指向 `latest_revision_id` |
| `POST` | `/api/v1/workflows/{id}/runs?userId=` | **立即运行**——执行已发布版本；`triggeredBy` 记为 `manual:<userId>` |

### 草稿生成器（内置）

| 方法 | 路径 | 说明 |
|---|---|---|
| `GET` | `/api/v1/workflows/draft/templates` | 列出内置草稿模板 |
| `POST` | `/api/v1/workflows/draft/preview-compile` | 任意 graph_json 试编译——不需要先建 workflow 行就能拿到诊断 |
| `POST` | `/api/v1/workflows/draft/generate` | **自然语言 → 工作流草稿**——你描述需求，agent 生成 graph_json + 编译诊断 |

### 运行查询 / 恢复

| 方法 | 路径 | 说明 |
|---|---|---|
| `GET` | `/api/v1/workflows/{id}/runs?limit=...` | 列某 workflow 最近 run（默认 50 条） |
| `GET` | `/api/v1/workflows/runs/paused?limit=...` | 列当前 workspace **所有 paused run**（运维入口） |
| `GET` | `/api/v1/workflows/runs/{runId}` | 单个 run 详情 + 全部 step 行（input / output / duration） |
| `POST` | `/api/v1/workflows/runs/{runId}/resume` | 从 `await_approval` 暂停恢复（系统在审批通过时自动调用，不需要前端手动调） |

::: tip 启动 run 的三条路径
1. **立即运行**——工作流必须**已启用且已发布**；`POST /api/v1/workflows/{id}/runs?userId=<id>` 带 `{"inputs":{...}}`，`triggeredBy` 记为 `manual:<userId>`
2. **通过 trigger**——在 [触发器](./triggers.md) 配一条 `target_type=workflow` 规则
3. **通过 `await_approval` 恢复**——`/runs/{runId}/resume` 把 paused run 推下去

只想验证图能不能编译、不想真跑，用 `/draft/preview-compile`（只编译、不入库、不真跑）。
:::

---

## 安全模型

### 三层 ACL 角色

| 角色 | 能干什么 |
|---|---|
| `workflow:author` | 编辑 draft、读自己的 run |
| `workflow:publisher` | 发布 revision；发布期跑静态 ACL 检查 |
| `workflow:operator` | 启停 trigger、cancel run、查看其它人的 run |

### Step 执行身份

每个 step 在 ExecutionContext 携带：
- `workspaceId`：必须等于 workflow 的 workspace
- `actingAgentId`：sequential / 3 个 aiworker mode → 该 step 的 agent；其它 mode → 发布者作为 fallback
- `triggeredBy` / `workflowId` / `revisionId` / `runId`：审计追溯

### 跨 workspace 隔离

发布期跑 `WorkflowAclValidator.checkAll(graphJson)`：
- `agentName` 引用的员工必须在当前 workspace 内
- `dispatch_channel` 的 channel 必须在 workspace allowlist 内
- `write_memory` 的 employeeId 必须在当前 workspace 内

任一不通过 → 发布失败，事务回滚，**不写 revision、不更新 latest_revision_id**。

### 与 [MCP 每 agent 工具绑定](./mcp.md) 的关系

工作流**不能**给员工额外的工具。Agent step 调工具时会跑 `AgentBindingService.getEffectiveToolNames(agentId)` 算出的同一套 ACL——员工在工作流里能用什么工具，跟它在普通对话里能用什么工具完全一致。

---

## 内置存储 URI（payload）

工作流的输入 / 输出 / 中间产物如果超过 4KB 默认阈值，会被自动写入 `aiworker_workflow_payload` 表（v1.3.0：单库存储）或本地文件系统兜底，并在 graph 里以 `payload://` URI 替代。这避免了大上下文撑爆 message column 的问题——参考 commit `9c81dba0 feat(workflow): payload fs fallback for medium-size payloads`。

```text
payload://run/abc123/step/enrich/output → 实际存储位置由后端解析
```

UI 渲染时按需 lazy-load。

---

## 数据模型

工作流系统涉及 8 张表：

| 表 | 用途 |
|---|---|
| `aiworker_workflow` | 工作流主体（id / name / workspace） |
| `aiworker_workflow_revision` | 已发布版本（整数 revision；graph_json 整体快照；不可变） |
| `aiworker_workflow_run` | 一次执行（runId / triggerSource / status / startedAt / endedAt） |
| `aiworker_workflow_run_step` | run 内每一步的 input/output/duration |
| `aiworker_workflow_run_pause` | await_approval 持久化暂停状态（重启后能恢复） |
| `aiworker_workflow_payload` | 大 payload 内置存储（payload URI 解析目标） |
| `aiworker_trigger` | 触发器配置（含 cron pattern_version） |
| `aiworker_trigger_event` | 事件去重 + rate limit 历史 |

---

## 已知限制

- **没有 loop step**——做不了"对数组逐项处理"。变通：用 `fan_out` 数个固定分支，或用 v2 的 `maxAttempts` / `reworkPolicy` 做重试
- **没有 invoke_skill step**——skill 必须挂在 agent 上由 agent 调用
- **没有跨 workspace 共享**——同一份工作流模板要复用到多个 workspace 需要复制
- **没有实时协作编辑**——同时间多人编辑同一草稿，**后写覆盖**
- **重试以节点为单位**——更细粒度的分支级重试尚未在界面暴露

---

## 相关链接

- [AI-Coding 研发闭环](./loopforge.md) —— 需求 → 发布 → 运行 → 交付 → 合并
- [触发器（Triggers）](./triggers.md) —— 工作流的事件入口
- [审批与安全](./security.md) —— `await_approval` 走的就是这条审批通道
- [数字员工](./agents.md) —— Step 里 `agentName` 引用的就是它们
- [多渠道接入](./channels.md) —— `dispatch_channel` 能投递到哪些渠道
- [记忆系统](./memory.md) —— `write_memory` 写到员工的哪份文件
