# AIWorker 对标 QoderWake — 数字员工能力补齐实施计划

> **版本**: v1.0
> **基线**: aiworker v2.1.0-SNAPSHOT · Flyway 最高版本 `V181`
> **目标**: 补齐"数字员工产品化外壳"，使 AIWorker 在岗位建模、IM 接活、记忆治理、任务收口四个维度对齐 QoderWake 1.0
> **周期**: 9 个阶段 · 约 20 人周（可 2 人并行压缩至 11 周）

---

## 目录

- [0. 目标与非目标](#0-目标与非目标)
- [1. 阶段总览](#1-阶段总览)
- [2. 全局工程约定（强制）](#2-全局工程约定强制)
- [3. 阶段一 · 统一任务看板](#3-阶段一--统一任务看板)
- [4. 阶段二 · 群聊多员工路由与记忆分层](#4-阶段二--群聊多员工路由与记忆分层)
- [5. 阶段三 · 岗位建模升级](#5-阶段三--岗位建模升级)
- [6. 阶段四 · 记忆治理（快照/时间线/回滚）](#6-阶段四--记忆治理快照时间线回滚)
- [7. 阶段五 · 自进化技能审计闭环](#7-阶段五--自进化技能审计闭环)
- [8. 阶段六 · 求助专家与人工接管](#8-阶段六--求助专家与人工接管)
- [9. 阶段七 · Workflow 输入输出契约](#9-阶段七--workflow-输入输出契约)
- [10. 阶段八 · 自主工作运行护栏](#10-阶段八--自主工作运行护栏)
- [11. 阶段九 · 设备注册表 · 通用 SSO · Trace](#11-阶段九--设备注册表--通用-sso--trace)
- [12. 测试与验收矩阵](#12-测试与验收矩阵)
- [13. 风险登记与回滚策略](#13-风险登记与回滚策略)
- [14. 里程碑排期](#14-里程碑排期)

---

## 0. 目标与非目标

### 0.1 目标（DoD）

以 QoderWake 1.0 的产品能力为标尺，补齐下列可验证能力：

| 编号 | 能力 | 对标 QoderWake | 验证方式 |
|---|---|---|---|
| G1 | 一个看板看到全部工作（群聊/定时/事件/API/团队） | 统一任务看板 | 4 类来源任务在同一页出现，可按来源/状态过滤 |
| G2 | 一个 IM 群背后多个员工自动分派 | @Waker + Wake-up Mode | 群里问"技术问题"和"数据问题"落到不同 Agent |
| G3 | 员工像员工：岗位档案、红线、入职、可分享 | Waker 管理 / 角色市场 | 一句话生成 identity/persona/bible；导出/导入员工包 |
| G4 | 记忆可查、可比、可回滚 | 记忆时间线 + 版本管理 | 记忆页看到时间线，选两个版本看 diff 并回滚 |
| G5 | 自进化技能可审计 | 自进化 Skill History/diff/回滚 | 技能页看得到 diff、能回滚、能处理进化冲突 |
| G6 | 答不准会去问人 | 求助专家 | Agent 触发 AskExpert，专家回复回流并可选沉淀 |
| G7 | 流程有输入表单与输出契约 | WakerFlow 输入字段 / return | 手工运行弹出字段表单；API 拿到结构化 return |
| G8 | 自动化有运行护栏 | 自主工作高级设置 | 可设最大运行次数/截止日期/单轮预算/隔离或累积 |
| G9 | 组织级可运维 | 企业版 SSO/设备/Trace | OIDC+SAML 可配；设备在线态可见；Trace 可查 |

### 0.2 非目标（本计划不做）

- **录制学习 / 个人分身**：依赖 macOS 原生 Computer Use 组件，与 Java 服务端主线无关，单独立项。
- **容器级沙箱**：现有 `WorkspacePathGuard` + `DangerousPattern` + 审批三重防线已覆盖主要风险，容器化另立安全专项。
- **移动端 / 语音唤醒 / 摄像头感知**：不在本期。
- **重写 Agent 运行时**：现有 StateGraph ReAct/Plan-Execute 不动。

---

## 1. 阶段总览

| 阶段 | 主题 | 迁移版本 | 后端人日 | 前端人日 | 依赖 |
|---|---|---|---|---|---|
| 一 | 统一任务看板 | V182 | 5 | 4 | 无 |
| 二 | 群聊多员工路由 + 记忆分层 | V183 | 6 | 3 | 无 |
| 三 | 岗位建模升级 | V184 | 3 | 4 | 无 |
| 四 | 记忆治理 | V185 | 5 | 4 | 无 |
| 五 | 自进化技能审计 | V186 | 3 | 3 | 无 |
| 六 | 求助专家 + 人工接管 | V187 | 5 | 3 | 无 |
| 七 | Workflow 输入输出契约 | V188 | 6 | 4 | 无 |
| 八 | 自主工作运行护栏 | V189 | 5 | 3 | 阶段七（可选） |
| 九 | 设备 / SSO / Trace | V190-V192 | 8 | 3 | 无 |

**关键路径**：一 → 二 → 六（IM 与人工协作主线）；四 → 五（治理主线）。
**可并行**：三 与 一/二 并行；七/八 与 四/五 并行；九 全程可独立并行。

---

## 2. 全局工程约定（强制）

所有阶段必须遵守，违反会在构建或 ArchUnit 阶段失败。

### 2.1 数据库迁移

- 目录：`aiworker-server/src/main/resources/db/migration/{h2,mysql,kingbase}/`
- 命名：`V{序号}__{snake_case}.sql`，**新增表必须三目录各写一份**
- 类型统一：`BIGINT` / `VARCHAR(n)` / `INT` / `TEXT` / `BOOLEAN` / `TIMESTAMP`
- 主键：**禁止自增**，应用侧 Snowflake（`IdType.ASSIGN_ID`）
- 方言差异：
  - H2 / Kingbase：表外 `CREATE INDEX IF NOT EXISTS idx_x ON t(col);`
  - MySQL：表内 `KEY idx_x (col),`，结尾 `) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;`，`update_time TIMESTAMP NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP`
- `FlywayRepairConfig` 会自动 `repair()`，checksum 不一致不会卡启动
- 每阶段迁移须包含**回滚脚本**段落（写在同文件末尾注释块，或独立 `docs/rollback/V18x__rollback.sql`）

### 2.2 后端分层

```
com/aiworker/{domain}/
├── model/        XxxEntity.java        @Data @TableName("aiworker_xxx") @TableId(ASSIGN_ID)
├── repository/   XxxMapper.java        extends BaseMapper<XxxEntity>
├── service/      XxxService.java       具体类，无接口
└── controller/   XxxController.java    /api/v1/... · R<T> · @Tag/@Operation
```

- 实体不继承 BaseEntity；`createTime` `@TableField(fill = INSERT)`、`updateTime` `(fill = INSERT_UPDATE)`、`deleted` `@TableLogic`
- Controller 统一 `@RequireWorkspaceRole("viewer"|"member"|"admin"|"owner")`
- **Long id 全链路按 String 传输**（全局 Jackson Long→String），前端禁止 `Number()` 转换

### 2.3 ArchUnit 硬性约束（新增代码会被扫描）

| 规则类 | 约束 |
|---|---|
| `AutoIncrementFreePrimaryKeyTest` | 禁止自增主键 |
| `StateKeyRegistrationCoverageTest` | 新增状态机状态必须在状态注册表登记 |
| `Goal/SkillStateKeyDoubleRegistrationTest` | 状态键禁止重复注册 |
| `ToolCallbackToolContextForwardArchTest` | 新工具 `ToolCallback` 必须转发 `ToolContext` |
| — | `CronJobRunner` 内禁止 `@Transactional` |

> 阶段二/六新增状态枚举与工具时，**必须先登记状态键**再写实现。

### 2.4 前端

| 位置 | 路径 |
|---|---|
| API | `src/api/index.ts`（按模块追加 `export const xxxApi = {...}`） |
| Store | `src/stores/useXxxStore.ts` |
| 页面 | `src/views/Xxx.vue`（子页面放 `src/views/Xxx/index.vue`） |
| 路由 | `src/router/index.ts`（`meta: { title, requiredCapability }`） |
| 国际化 | `src/i18n/locales/{zh-CN,en-US}.ts` |
| 组件 | `src/components/{module}/XxxModal.vue` |

- UI 库 Element Plus + TailwindCSS 4；所有文案走 `t('key')`
- id 类型一律 `string`

---

## 3. 阶段一 · 统一任务看板

> 对标：QoderWake v1.0「统一任务看板」——群聊派出的、定时执行的、事件触发的、API 调起的聚合在一屏
> 现状：`views/Teams.vue` 只覆盖 `agent/team/`；对话在 `Sessions`、定时/事件在 `Scheduler/RunHistoryPanel`、流程在 `Workflows`——四块屏

### 3.1 目标

单一看板聚合 4 类来源：`team_task` / `conversation` / `workflow_run` / `trigger_run`，统一状态机与过滤维度。

### 3.2 迁移 V182 · `task_board_projection`

新增**读模型投影表** `aiworker_task_board_item`（不改动四张源表，只做投影 + 回补，风险最低）：

| 字段 | 类型 | 说明 |
|---|---|---|
| `id` | BIGINT PK | Snowflake |
| `workspace_id` | BIGINT | 工作区隔离 |
| `source_type` | VARCHAR(32) | `team_task`/`conversation`/`workflow_run`/`trigger_run` |
| `source_id` | VARCHAR(64) | 源记录 id（字符串，兼容各源主键） |
| `title` | VARCHAR(512) | 展示标题 |
| `status` | VARCHAR(32) | 统一状态（见 3.3） |
| `agent_id` | BIGINT | 执行员工 |
| `team_id` | BIGINT | 所属团队（可空） |
| `requester` | VARCHAR(128) | 发起人 |
| `channel` | VARCHAR(32) | 来源渠道 `web`/`feishu`/`dingtalk`/`api`/... |
| `failure_count` | INT default 0 | 部分失败计数 |
| `waiting_reason` | VARCHAR(64) | `approval`/`expert`/`input`（可空） |
| `started_at` / `finished_at` | TIMESTAMP | 时间区间 |
| `sort_time` | TIMESTAMP | 排序键（默认 = create_time） |
| `metadata` | TEXT | 扩展 JSON |
| `create_time`/`update_time`/`deleted` | — | 标准审计字段 |

索引：`idx_board_ws_sort(workspace_id, sort_time)`、`idx_board_ws_status(workspace_id, status)`、`idx_board_source(source_type, source_id)`

> 三方言脚本：`V182__task_board_projection.sql`，h2 / mysql / kingbase 各一份。

### 3.3 统一状态机（**必须先登记状态键**）

```
queued → running → waiting_human ──┐
                    (approval|expert|input)
                                   ↓
                       completed | completed_with_failures | failed | cancelled
```

- 状态键注册位置：沿用现有状态注册表（与 `TeamTaskStatus` 同一套机制），新增 `TaskBoardStatus` 常量类
- 映射规则：
  - `team_task`：`pending`→`queued`、`in_progress`→`running`、`in_review`→`waiting_human(approval)`、`blocked`/`stale`→`queued`（保留原 status 到 metadata）
  - `workflow_run`：running→`running`、await_approval→`waiting_human(approval)`、completed 且 `failure_count>0`→`completed_with_failures`
  - `trigger_run`：成功→`completed`，失败→`failed`
  - `conversation`：仅纳入**运行中**的会话（有 `RunningConversationRegistry` 记录），结束即归档出板

### 3.4 后端类清单

```
aiworker-server/src/main/java/com/aiworker/taskboard/
├── model/TaskBoardItemEntity.java      投影实体
├── model/TaskBoardStatus.java          状态常量（登记用）
├── model/TaskBoardQuery.java           查询条件（source/status/agent/from/to/limit/offset）
├── repository/TaskBoardItemMapper.java extends BaseMapper
├── service/TaskBoardService.java       list()/stats()/get()/reconcile()
├── service/TaskBoardProjection.java    upsert(sourceType, sourceId, patch) —— 写穿透入口
├── source/TeamTaskSourceAdapter.java   监听 TeamTaskService 状态跃迁
├── source/WorkflowRunSourceAdapter.java
├── source/TriggerRunSourceAdapter.java
├── source/ConversationSourceAdapter.java
├── job/TaskBoardReconcileJob.java      cron 全量对账（补偿写穿透遗漏）
└── controller/TaskBoardController.java GET /api/v1/task-board · /stats · /{sourceType}/{sourceId}
```

**写穿透接入点（改动最小）**：
- `TeamTaskService.createTask/claimTask/completeTask/approveTask/retryTask/cancelTask` 每个出口调用 `TaskBoardProjection.upsert("team_task", id, patch)`
- `WorkflowRunner` / `WorkflowResumer` 状态变更处调用 `upsert("workflow_run", ...)`
- `TriggerEventIngestService` 执行记录落库后 `upsert("trigger_run", ...)`
- `RunningConversationRegistry` 注册/注销时 `upsert/remove("conversation", ...)`

### 3.5 前端

- `src/api/index.ts` 追加 `taskBoardApi`（`list`/`stats`/`get`）
- `src/stores/useTaskBoardStore.ts`
- 新增 `src/views/TaskBoard.vue`（筛选栏：来源 / 状态 / 员工 / 时间；卡片列表；单条详情抽屉跳回源页面）
- `src/router/index.ts` 注册 `task-board`，`requiredCapability: 'manage:agents'`
- i18n 前缀 `taskBoard.*`

### 3.6 验收标准（可测）

- [ ] 建一个团队任务 + 触发一次 workflow + 触发一次 trigger + 开一段对话 → 四条全部出现在 `/task-board`
- [ ] 按 `source_type` 过滤，每类都能单独筛出
- [ ] `await_approval` 的 workflow 在看板显示 `waiting_human` 且 `waiting_reason=approval`
- [ ] 停掉服务、手工删除一行投影 → 重启后 `TaskBoardReconcileJob` 自动回补
- [ ] `mvn test -Dtest=*ArchitectureTest` 通过（状态键已登记）
- [ ] 切换工作区，看板数据严格隔离

### 3.7 回滚

投影表为只读派生数据：删除 `TaskBoardController` 路由注册即下线；`DROP TABLE aiworker_task_board_item` 可安全执行（源表不受影响）。

---

## 4. 阶段二 · 群聊多员工路由与记忆分层

> 对标：@Waker — 一个 bot 背后多 Waker，按职责/默认/路由规则分派；群共享 / 成员 / 单聊三层记忆
> 现状：`ChannelMessageRouter.java:299` `channelEntity.getAgentId()` 一对一硬绑定

### 4.1 迁移 V183 · `channel_multi_agent_routing`

`aiworker_channel` 新增列（三方言）：

| 列 | 类型 | 说明 |
|---|---|---|
| `agent_ids` | TEXT | JSON 数组，候选员工（向后兼容：为空时回退 `agent_id`） |
| `default_agent_id` | BIGINT | 默认员工，接未命中请求或发起澄清 |
| `routing_rules` | TEXT | JSON 数组 `[{match:{type:keyword\|regex,value},agentId,priority}]` |
| `wake_mode` | BOOLEAN default false |  ложный→true 开启多员工派发/任务历史/记忆（对标 Wake-up Mode） |
| `response_rules` | TEXT | JSON：`atEnabled` / `messageRules[]`（关键词+冷却+附加指令）/ `scheduleRules[]` |

新增表 `aiworker_channel_chat_memory`：

| 字段 | 说明 |
|---|---|
| `id` / `workspace_id` / `channel_id` | |
| `chat_id` | IM 群/单聊标识 |
| `scope` | `group_shared` / `member` / `direct` |
| `sender_id` | `member`/`direct` 作用域下的成员标识（`group_shared` 为 NULL） |
| `topic_key` | 可选话题键 |
| `content` | 记忆正文（Markdown） |
| `source` | `system` / `human` / `agent` |
| `create_time`/`update_time`/`deleted` | |

索引：`idx_ccm_chat(chat_id, scope)`、`idx_ccm_member(chat_id, sender_id)`

### 4.2 后端类清单

```
com/aiworker/channel/
├── model/ChannelChatMemoryEntity.java
├── repository/ChannelChatMemoryMapper.java
├── routing/AgentRoutingResolver.java      ★ 新增决策层
│     · resolve(ChannelEntity, ChannelMessage) → Long agentId
│     · 优先级：显式指定(名字/@别名) > routingRules 命中 > LLM 轻量分类(可选) > defaultAgentId > agentId
├── routing/RoutingRuleEvaluator.java      keyword/regex 求值 + priority
├── service/ChannelChatMemoryService.java  read/write/search，按 scope 合并注入
└── controller/ChannelChatMemoryController.java
```

**改造点**（`ChannelMessageRouter.java`）：
- 299 行 `Long agentId = channelEntity.getAgentId();` → `Long agentId = routingResolver.resolve(channelEntity, message);`
- 676-678 行同理
- `wake_mode=true` 时：入站前加载 `group_shared` + 该 `sender_id` 的 `member` 记忆注入上下文；出站后由 `MemoryCaptureListener` 抽取可复用结论写入（写入前走 `MemoryHilService` 人工确认口径）
- `wake_mode=false` 时行为完全等同现状（保证向后兼容）

**状态键**：如为路由结果新增状态，需先登记。

### 4.3 前端

- `src/components/channels/ChannelEditModal.vue`：agent 选择改为**多选** + 默认员工单选 + 路由规则编辑器（关键词/正则 → 员工）+ Wake-up Mode 开关
- 群记忆管理入口：渠道详情 → 群记忆（按 scope/member/time/source 过滤，可编辑）

### 4.4 验收标准

- [ ] 一个钉钉群绑定 3 个员工（后端/数据/默认），问"这个报错怎么排查"落到后端员工，问"上周留存多少"落到数据员工，问"帮我整理一下"落到默认员工
- [ ] `wake_mode=false` 时行为与改造前一致（回归：现有 8 渠道冒烟）
- [ ] 群成员 A 说过的口径，成员 A 再问时命中其 `member` 记忆；成员 B 问同样问题不命中
- [ ] 路由规则命中优先于 LLM 分类；全部未命中时走默认员工或发起澄清
- [ ] `agent_ids` 为空的老渠道数据不受影响（兼容 `agent_id`）

### 4.5 回滚

`wake_mode` 默认 false 且 `agent_ids` 为空时解析器直接返回原 `agent_id`，属**行为等价回退**；如需彻底下线，将 `resolve()` 首行改为 `return channelEntity.getAgentId();` 即可，无需回滚迁移。

---

## 5. 阶段三 · 岗位建模升级

> 对标：Waker 管理 — 10 专岗 / identity.md + persona.md + bible.md / 红线 / 入职档案 / 分享 ID 与 `.wakerpack`
> 现状：5 个职业模板 + `AgentCreateWizard`，角色 = name + description + systemPrompt

### 5.1 迁移 V184 · `agent_role_profile`

`aiworker_agent` 新增列：

| 列 | 类型 | 说明 |
|---|---|---|
| `role_template_code` | VARCHAR(64) | 岗位模板编码（预置 10 个） |
| `role_files` | TEXT | JSON `{identity, persona, bible}` 三份 Markdown |
| `red_lines` | TEXT | 红线（禁止访问/修改/发布/外发），供 ToolGuard 与审批闸门消费 |
| `hired_at` | TIMESTAMP | 入职日期（拟人化档案） |
| `profile_json` | TEXT | 档案扩展（头像/配色/专长/协作关系） |

新增表 `aiworker_agent_pack`（导出/导入包）：

| 字段 | 说明 |
|---|---|
| `id`/`workspace_id`/`agent_id`/`name`/`version` | |
| `payload` | TEXT（角色文件 + 技能清单 + 连接器**类型** + 项目配置；**绝不含凭据**） |
| `share_code` | VARCHAR(64) 唯一，分享 ID |
| `expires_at` / `max_uses` / `used_count` | |
| `create_time`/`update_time`/`deleted` | |

### 5.2 后端

```
com/aiworker/agent/
├── model/AgentRoleFiles.java        identity/persona/bible 三件套模型
├── service/AgentRoleDraftService.java  ★ 一句话生成岗位草稿（LLM）
├── service/AgentPackService.java    export(shareCode)/import(pack|shareCode)/revoke
├── tool/...                         复用 AgentAuthoringTool
└── controller/AgentPackController.java  POST /api/v1/agents/{id}/pack
                                          POST /api/v1/agents/import
```

**岗位模板扩容**：5 → 10，新增 `项目管理员 / UI 设计师 / DevOps 工程师 / 群聊答疑专员 / 测试工程师`，模板定义放现有模板目录（与 `skill/template/` 平级），每个模板预捆技能 + 红线。

**红线闭环**：`red_lines` 由 `ToolGuard` 与 `approval/` 闸门读取，命中即转人工（而非仅提示）。

### 5.3 前端

- `AgentCreateWizard.vue` 增加"AI 生成岗位"步骤：一句话 → 生成 identity/persona/bible → 三段可编辑预览
- 员工详情增加「档案」区：姓名/岗位/入职日期/专长/红线
- 员工卡片操作增加「导出员工包 / 导入员工包」，导入前展示包内容清单与安全提示

### 5.4 验收标准

- [ ] 输入"负责官网前端维护，只改前端目录，发布需人确认"→ 生成三段角色文件，红线可被 ToolGuard 读取
- [ ] 导出包不含任何 token/secret（自动化扫描 `payload` 断言无 `sk-`/`token`/`password` 字样）
- [ ] 导入包到另一工作区，角色与技能清单还原，连接器需重新授权
- [ ] 预置岗位模板可从创建向导直接选中并一键建员工

---

## 6. 阶段四 · 记忆治理（快照/时间线/回滚）

> 对标：Memory — 分类卡片 + 时间线 + 版本管理（diff/回滚/整文件编辑）+ 换机器导出导入
> 现状：有 `MEMORY.md`/`PROFILE.md`/`SOUL.md`/`KNOWLEDGE.md` + 每日笔记 + Dreaming + `StructuredMemoryService` + `ContradictionDetector` + `MemoryHilService`；**缺版本层**

### 6.1 迁移 V185 · `memory_version`

新增 `aiworker_memory_version`：

| 字段 | 说明 |
|---|---|
| `id`/`workspace_id`/`agent_id` | |
| `scope_type` | `personal`/`project`/`group_shared`/`member`/`direct` |
| `scope_key` | 项目路径 / 群 id / 成员 id（personal 时为 agent_id） |
| `file_name` | `MEMORY.md`/`PROFILE.md`/... |
| `content` | TEXT 全文快照 |
| `version_no` | INT，同 scope+file 内自增 |
| `source` | `system`/`human`/`agent`/`restore` |
| `change_summary` | VARCHAR(512) |
| `create_time` | |

索引：`idx_mv_scope(scope_type, scope_key, file_name, version_no)`

### 6.2 后端

```
com/aiworker/memory/
├── model/MemoryVersionEntity.java
├── repository/MemoryVersionMapper.java
├── service/MemoryVersionService.java
│     · snapshot(scope, file) —— 写入前落快照（AOP 或显式调用）
│     · timeline(scope, from, to, source) 
│     · diff(v1, v2) —— 行级 diff
│     · restore(versionId) —— 覆盖式回滚（生成一条 source=restore 新版本，不物理删历史）
│     · export(scope)/import(scope, zip)
├── aspect/MemoryVersionAspect.java   ★ 拦截 WorkspaceMemory* 写入，自动快照
└── controller/MemoryVersionController.java
```

**注意**：`restore()` 采用"追加新版本"而非删除历史，保证可追溯（与 QoderWake 语义一致）。
`WorkspaceMemoryArchiveService` 已有 ZIP 机制，export/import 直接复用。

### 6.3 前端（`views/Memory/`）

- 分类卡片 → 时间线（按日期/来源过滤，点开看单条变更）
- 版本管理抽屉：选版本 → 看 diff → 回滚；支持"编辑完整文件"
- 导出/导入按钮

### 6.4 验收标准

- [ ] 连续 3 天产生记忆变更 → 时间线出现 3 天条目，可按 source 过滤
- [ ] 选 v1 与 v3 → diff 正确展示增删行
- [ ] 回滚到 v1 → 内容恢复，且版本列表新增一条 `source=restore`（历史不被删）
- [ ] 导出 ZIP → 换工作区导入 → 记忆内容一致
- [ ] 快照对主流程性能影响 < 5%（写入异步化）

---

## 7. 阶段五 · 自进化技能审计闭环

> 对标：自进化 Skill — Waker 级开关 / 版本 History / diff / 回滚 / 进化冲突合并
> 现状：`SkillRoutineMiner`/`Promoter`/`ReflectionService`/`SnapshotService`/`CuratorJob` 已有；`V177` 已有 `skill_origin_and_snapshot` 字段，**UI 未消费**

### 7.1 迁移 V186 · `skill_evolution_proposal`

新增 `aiworker_skill_evolution_proposal`：

| 字段 | 说明 |
|---|---|
| `id`/`workspace_id`/`skill_id`/`agent_id` | |
| `base_version` / `proposed_content` / `proposed_summary` | |
| `diff_text` | TEXT 预计算 diff |
| `status` | `pending`/`accepted`/`rejected`/`merged`/`conflict` |
| `conflict_reason` | VARCHAR(512) |
| `source_task_id` | 触发进化的任务 |
| `create_time`/`update_time`/`deleted` | |

### 7.2 后端

```
com/aiworker/skill/
├── model/SkillEvolutionProposalEntity.java
├── repository/SkillEvolutionProposalMapper.java
├── service/SkillEvolutionService.java
│     · propose(skillId, content, sourceTaskId) —— 与 base 比对，冲突置 conflict
│     · accept/reject/merge(proposalId, mergedContent)
│     · history(skillId) / diff(p1, p2)
└── controller/SkillEvolutionController.java
```

改造 `SkillRoutinePromoter`：不直接写技能，改为**生成 proposal**；`allowSelfEvolution` 开关为 true 时自动 accept，false 时进待审队列。

### 7.3 前端（`views/SkillMarket/`）

- Origin 筛选（内置 / 上传 / 自进化）
- 技能详情 → History（版本列表 + diff）
- 进化冲突对话框：保留当前 / 接受提案 / 手动合并三选一

### 7.4 验收标准

- [ ] 跑一次复杂任务 → 产生 1 条 proposal；开关关闭时状态为 `pending` 不生效
- [ ] 冲突场景能正确标记 `conflict` 并三选一处理
- [ ] 回滚某版本后，用固定样例任务重跑，行为与历史版本一致
- [ ] 现有自动进化链路无回归（`SkillRoutineMinerTest` 通过）

---

## 8. 阶段六 · 求助专家与人工接管

> 对标：@Waker 求助专家 — 答不准时带问题去找人，确认后回到原任务并沉淀
> 现状：只有审批（approve/deny），**没有"请教"**；无人工接管对话界面

### 8.1 迁移 V187 · `expert_assist`

`aiworker_expert`：
`id`/`workspace_id`/`name`/`specialties`(TEXT)/`channel_id`/`im_user_id`/`enabled`/`create_time`/`update_time`/`deleted`

`aiworker_expert_request`：

| 字段 | 说明 |
|---|---|
| `id`/`workspace_id`/`agent_id`/`conversation_id` | |
| `expert_id` | 求助对象 |
| `question` / `context` | TEXT |
| `status` | `pending`/`answered`/`expired`/`cancelled` |
| `answer` / `answered_by` / `answered_at` | |
| `promoted_to_kb_id` | 确认结论沉淀到的知识库（可空） |
| `create_time`/`update_time`/`deleted` | |

### 8.2 后端

```
com/aiworker/expert/
├── model/ExpertEntity.java / ExpertRequestEntity.java
├── repository/ExpertMapper.java / ExpertRequestMapper.java
├── service/ExpertService.java         专家 CRUD
├── service/ExpertAssistService.java    ask/promote/expire
├── channel/ExpertNotifyBridge.java     复用现有 channel/ 推送到 IM
├── tool/AskExpertTool.java             ★ 新工具（必须转发 ToolContext）
└── controller/ExpertController.java
```

**人工接管**：`ChatController`/`ChannelMessageRouter` 增加 `takeover` 状态位——接管期间 Agent 不响应，人回复直接作为 assistant 消息入库；交还时保留上下文。

### 8.3 前端

- `views/ChatConsole.vue`：「求助专家」按钮（选专家 + 附上下文）、「人工接管 / 交还」切换
- `views/Enterprise/` 或 `views/Security/` 下专家管理页
- 专家待办入口：pending 请求列表，可直接回复

### 8.4 验收标准

- [ ] Agent 遇到知识盲区自动调用 `AskExpertTool`，专家 IM 收到带上下文的问题
- [ ] 专家回复后，答案回到原会话并继续任务；可选择沉淀到知识库
- [ ] 人工接管期间 Agent 静默；交还后能基于人给的结论继续
- [ ] ArchUnit `ToolCallbackToolContextForwardArchTest` 通过
- [ ] 超时未答的请求自动 `expired` 并通知发起人

---

## 9. 阶段七 · Workflow 输入输出契约

> 对标：WakerFlow — 结构化运行输入表单 / 显式 return 输出 / 节点级失败改进 / 画布
> 现状：编译器 + Schema 校验 + 7 step mode + revision 已很强；缺输入表单、输出契约、失败驱动改进、画布

### 9.1 迁移 V188 · `workflow_io_contract`

`aiworker_workflow` 新增：`input_schema` TEXT（字段定义 JSON：name/type/description/required/default/sensitive）、`output_schema` TEXT、`return_expr` TEXT
`aiworker_workflow_execution` 新增：`input_json` TEXT、`output_json` TEXT、`failure_count` INT default 0、`waiting_reason` VARCHAR(64)

### 9.2 后端

```
com/aiworker/workflow/
├── model/WorkflowInputField.java      字段定义模型
├── service/WorkflowInputFormService.java   schema → 表单；运行时校验（必填/类型/JSON）
├── service/WorkflowOutputService.java      return 求值与 schema 校验
├── service/WorkflowFailureAdvisor.java ★ 从失败节点生成改进草稿（带错误上下文）
└── controller/ 追加 /{id}/input-schema · /runs/{runId}/output
```

- 运行态新增 `completed_with_failures`（`failure_count > 0`），同步投影到阶段一看板
- 手工运行时后端按 `input_schema` 返回表单定义，前端动态渲染

### 9.3 前端（`views/Workflows/`）

- 运行对话框：按 schema 动态渲染输入表单（必填校验、JSON 类型校验）
- 运行结果页：结构化输出 + 原始产物链接 + 失败节点徽标
- 失败节点上「从此失败改进流程」入口 → 打开编辑草稿
- （可选）画布视图：基于已有 step 结构渲染 stage/并行/依赖

### 9.4 验收标准

- [ ] 定义 2 个输入字段（1 必填 1 有默认值）→ 运行时表单正确渲染，缺失必填被拒
- [ ] `return_expr` 求值结果写入 `output_json`，API 可取到结构化结果
- [ ] 某节点失败但流程继续 → 状态为 `completed_with_failures`，看板显示徽标
- [ ] 点「从此失败改进」→ 生成的草稿包含原节点错误摘要

---

## 10. 阶段八 · 自主工作运行护栏

> 对标：自主工作 — 4 种触发 + 每任务 5 触发 + 最大运行次数/截止日期/最大轮次/单轮预算/输出格式/允许追问/隔离或累积
> 现状：trigger 6 pattern + 事件治理（去重/限速/自循环过滤/递归保护）**已更强**；缺运行侧护栏与轮询触发

### 10.1 迁移 V189 · `automation_run_guard`

`aiworker_trigger` 新增：`poll_config` TEXT、`max_runs` INT、`end_at` TIMESTAMP、`max_turns` INT、`per_run_budget` BIGINT、`run_mode` VARCHAR(16)（`isolated`/`cumulative`）、`allow_followup` BOOLEAN、`output_format` TEXT

新增 `aiworker_trigger_session_key`：`id`/`trigger_id`/`business_key`/`conversation_id`/`last_run_at`
（对标 `wakeSessionUniqueId`，让 API 调用续接同一业务对象会话）

### 10.2 后端

```
com/aiworker/trigger/
├── service/TriggerPollService.java     ★ 轮询触发（游标 + 去重键 + 间隔）
├── service/TriggerRunGuard.java        预算/轮次/次数/截止日期拦截
├── service/TriggerSessionKeyService.java  businessKey → conversation 复用
└── 改造 TriggerEventIngestService：入口先过 RunGuard
```

### 10.3 验收标准

- [ ] 设 `max_runs=3` → 第 4 次不再触发，任务自动暂停
- [ ] 设 `end_at` 过期 → 不再触发
- [ ] `per_run_budget` 超限 → 本轮终止并留痕
- [ ] 相同 `business_key` 的两次 API 调用复用同一会话；不同 key 各起新会话
- [ ] 轮询触发对无推送能力的源可正常工作，游标不会重复处理

---

## 11. 阶段九 · 设备注册表 · 通用 SSO · Trace

### 11.1 V190 · `device_registry`

`aiworker_device`：`id`/`workspace_id`/`name`/`host_id`/`status`（`online`/`offline`/`degraded`）/`last_heartbeat_at`/`capabilities` TEXT/`agent_ids` TEXT
后端 `device/DeviceRegistryService`（注册/心跳/在线判定）；`AgentEntity.runtime_device_id` 绑定运行环境。
前端：设置 → 设备，显示在线态与承载员工。

### 11.2 V191 · `sso_provider`

`aiworker_sso_provider`：`id`/`workspace_id`/`type`（`oidc`/`saml`）/`display_name`/`metadata` TEXT/`enabled`
后端 `auth/sso/` 新增 `OidcSsoProvider` / `SamlSsoProvider`（保留现有 `FeishuSsoProvider`）。
验收：OIDC 与 SAML 各配通一家 IdP，登录后正确映射工作区。

### 11.3 V192 · `trace_span`

`aiworker_trace_span`：`id`/`workspace_id`/`trace_id`/`span_id`/`parent_span_id`/`conversation_id`/`agent_id`/`name`/`kind`/`start_time`/`end_time`/`status`/`attributes` TEXT
后端基于现有 `GraphEventPublisher` 增加 span 埋点；前端设置 → Trace 查询页。

---

## 12. 测试与验收矩阵

### 12.1 每层必测

| 层 | 要求 |
|---|---|
| 迁移 | 三方言各启动一次验证（H2 本地 / MySQL / Kingbase profile） |
| 服务 | 新增 Service 至少 1 个单测覆盖主路径 + 1 个边界 |
| 架构 | `mvn test -Dtest=*ArchitectureTest` 全绿（状态键、主键、ToolContext） |
| 契约 | 新增 Controller 必须在 `OpenApiExposedAccessTest` / `OpenApiLockedDownAccessTest` 语义下显式声明放行或锁定 |
| 前端 | `pnpm lint` 通过；新增页面手工冒烟 |

### 12.2 跨阶段回归清单（每阶段结束跑一遍）

1. 8 个 IM 渠道收发光冒烟
2. 团队任务建/派/完成/审批/重试/取消全链路
3. Workflow 7 种 step mode 各跑一次
4. 6 种 trigger 各触发一次
5. 技能安装 → 使用 → 自进化 → 回滚
6. 知识库消化 → 检索 → 引用溯源
7. 审批三条链路（渠道 / WebChat / 工作流）

---

## 13. 风险登记与回滚策略

| 风险 | 影响 | 缓解 | 回滚 |
|---|---|---|---|
| 阶段二改 `ChannelMessageRouter` 影响 8 渠道 | 高 | `wake_mode` 默认 false + `agent_ids` 为空走原逻辑；灰度单渠道 | `resolve()` 首行改回 `getAgentId()` |
| 阶段一投影与源数据不一致 | 中 | `TaskBoardReconcileJob` 定时对账 | 删表即下线，源数据无损 |
| 阶段五改造 `SkillRoutinePromoter` 打断自动进化 | 中 | 新 Proposal 走并行链路，开关默认沿用现值 | 关闭 Proposal 开关即回旧链路 |
| 阶段四快照写入放大 | 中 | 异步落快照 + 同 scope 同文件节流 | 摘除 `MemoryVersionAspect` |
| 三方迁移漏写 kingbase（V181 已有先例） | 中 | 每阶段 checklist 强制三方言 diff 比对 | 补齐脚本后 `flyway repair` |
| ArchUnit 状态键未登记导致构建失败 | 低 | 先登记再实现 | 补登记 |
| 阶段八预算拦截误杀正常任务 | 中 | 默认不设限（NULL = 不限制） | 置 NULL 即关闭 |

---

## 14. 里程碑排期

| 里程碑 | 内容 | 出口标准 |
|---|---|---|
| **M1**（第 3 周） | 阶段一 + 阶段三 | G1、G3 达成；看板聚合 4 源；岗位模板 10 个 |
| **M2**（第 6 周） | 阶段二 + 阶段四 | G2、G4 达成；群聊多员工路由可用；记忆可回滚 |
| **M3**（第 9 周） | 阶段五 + 阶段六 | G5、G6 达成；自进化可审计；求助专家闭环 |
| **M4**（第 13 周） | 阶段七 + 阶段八 | G7、G8 达成；流程有契约；自动化有护栏 |
| **M5**（第 20 周） | 阶段九 | G9 达成；SSO/设备/Trace 上线 |

### 14.1 开工顺序建议

阶段一与阶段三**零依赖且感知最强**，建议同时开工：
- 后端 A：阶段一（`taskboard/` 全新包，不碰存量代码，风险最低）
- 后端 B：阶段三（改 `aiworker_agent` 加列 + 新模板，独立）
- 前端：阶段一看板页 + 阶段三创建向导改造

### 14.1.1 开工前需先修的既有问题

- `src/test/java/com/aiworker/architecture/StateKeyRegistrationCoverageTest.java:46` 仍按旧包路径 `src/main/java/com/aiworker/agent/AgentGraphBuilder.java` 读取源码，包已迁移到 `com.aiworker`，该测试会 `fail("Cannot find AgentGraphBuilder.java")`。开工前先修正该路径，否则阶段验收里的"架构测试全绿"无法判定。

### 14.2 第一步（可立即执行）

1. 建 `V182__task_board_projection.sql` × 3 方言
2. 建 `com.aiworker.taskboard` 包骨架：Entity / Mapper / Service / Controller
3. 在 `TeamTaskService` 的状态跃迁出口挂 `TaskBoardProjection.upsert(...)`
4. 前端 `views/TaskBoard.vue` + 路由 + i18n
5. 建团队任务，确认看板出现该条 → 阶段一骨架闭环

---

## 附录 A · 迁移版本分配表

| 版本 | 阶段 | 内容 |
|---|---|---|
| V182 | 一 | `aiworker_task_board_item` |
| V183 | 二 | `aiworker_channel` 加列 + `aiworker_channel_chat_memory` |
| V184 | 三 | `aiworker_agent` 加列 + `aiworker_agent_pack` |
| V185 | 四 | `aiworker_memory_version` |
| V186 | 五 | `aiworker_skill_evolution_proposal` |
| V187 | 六 | `aiworker_expert` + `aiworker_expert_request` |
| V188 | 七 | `aiworker_workflow`/`aiworker_workflow_execution` 加列 |
| V189 | 八 | `aiworker_trigger` 加列 + `aiworker_trigger_session_key` |
| V190 | 九 | `aiworker_device` |
| V191 | 九 | `aiworker_sso_provider` |
| V192 | 九 | `aiworker_trace_span` |

## 附录 B · 每阶段提交检查清单

- [ ] 三方言迁移脚本齐全且类型/索引写法符合方言
- [ ] 新增状态键已在状态注册表登记
- [ ] 实体使用 `ASSIGN_ID`，审计字段与 `@TableLogic` 正确
- [ ] Controller 标注 `@RequireWorkspaceRole`，并在 OpenAPI 放行/锁定测试中显式声明
- [ ] 新增 `ToolCallback` 转发了 `ToolContext`
- [ ] 前端 id 全为 `string`，文案走 `t()`
- [ ] i18n 中英双语补齐
- [ ] 单测 + 架构测试通过
- [ ] 回滚方案已写入 `docs/rollback/`
