---
title: SOP + OKF 操作手册
description: 从制度文档到可执行 SOP：知识库、OKF 导入导出、交叉链接、AI 生成/改写、版本、员工分支与托盘操作。
---

# SOP + OKF 操作手册

> 适用版本：AIWorker 2.1.0-SNAPSHOT（2026-11）
>
> 目标：让你从「一份制度文档」走到「一个能被员工执行的 SOP」，并且知道如何复用、改写、分分支和跨知识库链接。

---

## 1. 两个核心概念

| 概念 | 是什么 | 在 AIWorker 里在哪 |
|---|---|---|
| **OKF** | 一套「概念页 + 链接 + 引用」的知识包格式，可 zip 导入/导出 | Wiki 知识库 → 「OKF 知识包」Tab |
| **SOP** | 会话内的流程状态机：节点 + 边 + 槽位 + 节点级工具白名单 | 左侧导航 → 「SOP 流程」 |

典型闭环：

```text
制度原文
  → OKF 概念页（Wiki）
  → 文档发现建议（可选）
  → SOP 草稿（AI 生成 / 手写 / 复制）
  → 校验 → 发布
  → Router 命中触发意图
  → 按节点执行 / 转人工
  → 反馈 / 版本 / 员工分支
```

---

## 1.5 界面说明（SOP 页面）

- 右上角：`AI 生成`、`AI 改写`、`复制`、`版本`、`员工分支`、`新建`、`刷新`、`帮助文档`。
- 编辑器顶部状态条：当前状态 / 版本 / 节点数 / 边数；员工分支会显示「员工分支」标识。
- **底部工具托盘**：
  - 页面最下方有一条常驻工具条，包含「员工分支」和「版本」两个入口；
  - 点击后展开托盘，托盘内容区域同时支持**横向和纵向滚动**，表格列不会被裁掉；
  - 拖拽托盘顶部边缘可调整高度（默认约 300px，最低 180px）；
  - 托盘右上角可「收起」，编辑区会重新占满高度；
  - 托盘中的「员工」列显示员工名，「分支版本 / 主版本基线 / 同步状态」可完整查看。

---

## 2. 新建知识库并上传文档

1. 打开左侧导航 **知识库 / Wiki**。
2. 点击「新建知识库」，填写名称和描述。
3. 进入该知识库，切到 **原始材料** Tab：
   - 点击上传，支持 PDF / DOCX / Markdown / TXT 等；
   - 或点击「粘贴文本」直接贴入制度内容。
4. 上传后系统会自动走摄取流水线：
   - 解析 → 分块 → 生成 Wiki 页面 → 建立 `[[链接]]` / 引用；
   - 在「页面」Tab 可以看到生成的概念页。
5. 如果希望外部系统调用，可在 **设置 → API Key / 开放 API** 中生成 Key，再使用 `/api/v1/open/kb/**`。

> 提示：知识库页面是 SOP 的「事实来源」。SOP 节点里的 `knowledgeScope` 会指向这些概念页。

---

## 3. 导入 / 导出 OKF 概念包

### 3.1 导出

1. 进入知识库 → **OKF 知识包** Tab。
2. 点击「导出 zip」。
3. 导出内容包括：
   - `index.md`：按概念类型分组的目录；
   - `log.md`：更新日志；
   - `sources/`、`topics/`、`playbooks/`、`rules/`、`query-analysis/` 下的概念页。

### 3.2 导入

1. 准备一个 zip，结构如下：

```text
bundle.zip
├── index.md
├── playbooks/order-cancel.md
├── topics/order.md
└── rules/refund-authority.md
```

2. 在 **OKF 知识包** Tab 点击「导入 zip/md」，选择文件。
3. 系统会：
   - 按 frontmatter 的 `type` 映射 pageType；
   - 直接写入 Wiki 页面（不重新跑 LLM，内容保真）；
   - 创建一条 provenance 原始材料，页面标记为人工维护。
4. 导入结果会显示 `created / updated / skipped / errors`。

概念页 frontmatter 示例：

```markdown
---
type: Playbook
title: 订单取消流程
description: 客户取消已创建订单的标准流程
aliases: [取消订单, 退单]
---
# Summary
覆盖取消已创建订单的标准流程。

# Content
1. 收集订单号
2. 校验订单状态
3. 执行取消

# Citations
[1] [订单管理办法](aiworker://wiki/raw/1)
```

支持的 `type`：

- `Source Document`
- `Source Section`
- `Topic`
- `Playbook`
- `Business Rule`
- `Query Analysis`

---

## 4. 知识库之间的交叉链接

### 4.1 语法

在 Wiki 页面正文里写：

```markdown
[[目标知识库ID/slug]]
[[目标知识库ID/slug|显示文字]]
```

例如目标知识库 ID 是 `2123392977465896962`，页面 slug 是 `order-cancel`：

```markdown
退款规则见 [[2123392977465896962/rules-refund-authority|退款审批权限]]。
```

### 4.2 如何拿到目标知识库 ID

三种方式：

1. 打开目标知识库，浏览器地址栏的 `kbId` 参数；
2. 调用 `GET /api/v1/wiki/knowledge-bases`，返回的 `data[].id`；
3. 在 Agent 绑定知识库的页面，列表项通常会显示 ID。

### 4.3 规则与注意事项

| 规则 | 说明 |
|---|---|
| 必须是 **kbId/slug** | 跨库只认 slug，不认标题；标题方式仅限同一知识库内 |
| 显示文字可选 | 不写 `|显示文字` 时，链接文字默认是 slug |
| 不做存在性校验 | 渲染时不会查目标库；slug 失效时点击后由目标库提示页面不存在 |
| 不算入本站断链 | 跨库链接会从本库 broken-link lint 中豁免 |
| 不回填目标库反链 | `outgoingLinks` 记在源页面；目标知识库的「反向链接」不会出现该引用 |
| OKF 导出会转成绝对链接 | 导出时转为 `aiworker://wiki/knowledge-bases/<kbId>/pages/<slug>`，不转相对路径 |
| 目标库要可见 | 点击链接会用 `kbId + slug` 打开目标库；当前账号必须能访问该库 |

### 4.4 同库链接 vs 跨库链接

```markdown
同库：[[order-cancel]]                  # slug
同库：[[订单取消流程]]                   # 标题（兼容写法）
同库别名：[[order-cancel|取消流程]]
跨库：[[2123392977465896962/order-cancel|取消流程]]
```

---

## 5. 创建 SOP

### 5.1 方式 A：AI 生成（推荐）

1. 打开 **SOP 流程** 页面。
2. 点击 **AI 生成**。
3. 填写：
   - 名称（可选）；
   - 业务描述（必填）：例如「客户投诉后先核验身份，再判断风险，金额超过 2000 转人工」；
   - 补充资料（可选）：粘贴制度原文。
4. 点击「生成草稿」。
5. 生成结果会填入编辑器，并显示校验结果；确认后点击「保存」。
6. 点击「发布」后，Router 才会把它纳入可触发列表。

> 如果模型不可用，系统会返回一个可运行的三节点基础草稿，并给出 warning；不会卡住页面。

### 5.2 方式 B：复制现有 SOP

1. 在左侧列表选中一个已发布 SOP。
2. 点击 **复制**。
3. 生成 `xxx (副本)` 的 draft，修改少量节点后发布。

### 5.3 方式 C：从版本历史恢复

1. 选中 SOP → 点击 **版本**。
2. 选择历史版本 → **回滚**。
3. 回滚后状态变为 `draft`，确认后再发布。

### 5.4 方式 D：直接编辑 JSON

点击「新建 SOP」，在右侧 JSON 编辑器里编写图结构，然后「校验 → 保存 → 发布」。

---

## 6. SOP JSON 结构

```json
{
  "schemaVersion": "1",
  "startNodeId": "collect",
  "terminalNodeIds": ["done"],
  "nodes": [
    {
      "nodeId": "collect",
      "type": "collect_info",
      "name": "收集信息",
      "instruction": "向用户收集订单号和退款原因",
      "expectedInfo": ["order_id", "reason"],
      "allowedActions": ["ask_user", "advance"],
      "allowedTools": [],
      "knowledgeScope": {
        "kbId": "2123392977465896962",
        "concepts": ["topics/complaint", "rules/refund-authority"]
      }
    },
    {
      "nodeId": "done",
      "type": "terminal",
      "name": "完成",
      "instruction": "向用户反馈结果",
      "allowedActions": ["reply"],
      "allowedTools": []
    }
  ],
  "edges": [
    { "from": "collect", "to": "done", "condition": "信息齐全" }
  ]
}
```

节点类型：

| type | 用途 |
|---|---|
| `collect_info` | 向用户收集信息 / 槽位 |
| `action` | 判断、检索知识、调用工具 |
| `handoff` | 转人工 |
| `subflow` | 进入子 SOP（必须填 `subSopId`） |
| `terminal` | 结束并反馈 |

节点字段：

| 字段 | 说明 |
|---|---|
| `nodeId` | 节点唯一 id |
| `name` | 节点名称 |
| `instruction` | 自包含的业务指令（LLM 只看当前节点及直接后继） |
| `expectedInfo` | 本节点要收集的槽位 |
| `allowedActions` | `ask_user` / `reply` / `advance` / `handoff_human` / `call_tool:<工具名>` |
| `allowedTools` | 节点级工具白名单；为空表示不额外限制 |
| `knowledgeScope` | `{ "kbId": "...", "concepts": ["..."] }`，当前节点可用的知识范围 |
| `subSopId` | 子 SOP 的数字 id |
| `condition` | 分支提示（由 LLM 判断） |

校验规则：

- 节点 id 唯一；
- `startNodeId` 必须存在；
- 至少一个 `terminalNodeIds`；
- 所有边引用必须存在；
- 所有节点从 start 可达；
- 所有节点能到达至少一个终止节点；
- `subflow` 必须填 `subSopId`。

---

## 7. AI 改写现有 SOP

1. 选中一个 SOP。
2. 点击 **AI 改写**。
3. 输入一句话，例如：
   - 「把第 3 步改成必须转人工审批」；
   - 「金额超过 5000 时增加财务节点」；
   - 「把收集订单号拆成订单号 + 手机号后四位」。
4. 生成结果会填入编辑器，检查后保存。
5. 如果模型不可用，原流程保持不变，并提示 warning。

---

## 8. 版本与员工分支

### 8.1 版本

- 创建、更新、发布都会写 `aiworker_sop_revision` 快照。
- 编辑已发布 SOP 会自动升 patch 版本（如 `1.0.0 → 1.0.1`）并转为 `draft`。
- 「版本」面板可查看历史并回滚；回滚后仍需重新发布。

### 8.2 员工分支

1. 选中一个已发布 SOP。
2. 点击 **员工分支**。
3. 选择员工 → 「创建/打开分支」。
4. 分支头部版本独立（例如 `1.0.1`），编辑后状态为 `diverged`。
5. 常用操作：
   - **同步主版本**：把主版本内容拉进分支；
   - **晋升主版本**：把分支内容推回主版本（主版本升版）；
   - **回到主版本**：查看/编辑共享主版本；
   - **版本**：查看分支自己的版本并回滚。
6. 运行时 Router 会按会话员工选择分支，会话状态里会显示「（员工级分支）」。

> 分支的作用：不同员工可以有自己的流程版本，不需要复制整个 SOP。

---

## 9. SOP 绑定员工 / 触发

- `agentId` 为空：工作区级 SOP，任何员工都可能命中。
- `agentId` 指定：只有该员工命中。
- 触发意图 `triggerIntents` 决定 Router 是否进入该 SOP。
- 多员工、多 SOP 时，Router 先做词法打分；有候选但词法不足时才调用 LLM tie-break；完全无信号不会调用 LLM。
- 同一 SOP 一旦进入，会话会固定在当前节点；完成后可以再次触发。

> 注意：雪花 ID 在 JavaScript 中会丢精度。通过 API 绑定员工时请把 `agentId` 作为**字符串**传，例如 `"2117501480690319361"`。

---

## 10. 测试与验证

### 10.1 校验 SOP

```bash
curl -X POST http://localhost:18088/api/v1/sops/123456/validate \
  -H "Authorization: Bearer <token>" \
  -H "X-Workspace-Id: 1"
```

### 10.2 查看会话 SOP 状态

```bash
curl http://localhost:18088/api/v1/sops/conversations/<conversationId>/state \
  -H "Authorization: Bearer <token>" \
  -H "X-Workspace-Id: 1"
```

返回示例：

```text
SOP: 复杂售后投诉处理（客服分支） | 版本: 1.0.1（员工级分支） | 状态: active | 节点: 受理投诉
```

### 10.3 跨库链接验证

1. 在源知识库页面写入 `[[<目标KB ID>/<slug>|显示文字]]`。
2. 打开该页面，点击链接。
3. 浏览器应跳转到 `/wiki?kbId=<目标KB ID>&slug=<slug>`。
4. 如果目标页不存在，目标知识库会显示页面不存在。

---

## 11. 常见问题

| 问题 | 原因 / 处理 |
|---|---|
| AI 生成只得到三节点基础草稿 | 模型不可用/超时；检查「设置 → 模型」 |
| AI 改写没有变化 | 模型超时；原图会保持不变并提示 warning |
| 发布后 Router 不命中 | 检查 `status=published`、`triggerIntents`、`agentId` 是否匹配 |
| 分支没有生效 | 确认分支 `status=active` 且会话员工与分支 `agentId` 一致 |
| 跨库链接点击 404 | 目标 slug 不存在，或当前账号无权访问目标知识库 |
| 跨库链接没有反链 | 跨库引用只记录在源页面，不回填目标库反链 |
| 导入 OKF 后中文乱码 | 确认文件为 UTF-8；系统已兼容 UTF-8 BOM |
| 会话一直停在某节点 | 调用 `sop_status` 查看，必要时 `sop_handoff` 或取消会话 SOP |

---

## 12. 推荐操作顺序（第一次使用）

1. 新建知识库 → 上传制度文档。
2. 在 Wiki 页面里补充 `[[同库链接]]` 和必要的 `[[跨库链接]]`。
3. 打开 OKF 知识包 → 导出一次，确认结构。
4. 打开 SOP 流程 → AI 生成 → 修改 → 校验 → 发布。
5. 用目标员工的会话发一句触发意图，检查 `/sops/conversations/<id>/state`。
6. 需要个性化时：创建员工分支 → 修改 → 晋升主版本。
7. 完成后把 SOP 和 OKF 包纳入版本管理（导出 zip / 备份数据库）。