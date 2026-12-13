# 数字员工生产迁移说明（PPT 文件助手 + SRM/TMS/WMS）

> 迁移日期：2026-12-10  
> 迁移范围：本地环境的 9 个数字员工（PPT 文件助手 1 个、SRM 6 个、TMS 1 个、WMS 1 个）  
> 配套 SQL：[2026-12-10_agents_prod.mysql.sql](./sql/2026-12-10_agents_prod.mysql.sql)

## 1. 迁移结论

- **员工配置**（提示词、类型、最大迭代、图标、禁用开关）通过 SQL 迁移，脚本幂等，可重复执行。
- **技能/工具/知识库绑定**通过 SQL 按“名称”解析目标环境 ID，避免生产与本地 ID 不一致。
- **工作流**：`SRM 需求开发流程` 通过独立 SQL 迁移最新已发布版本（revision 5），图形中的 `agentId` 依赖员工迁移脚本保留的 ID。
- **无法通过 SQL 迁移的内容**：知识库文档正文、数据源连接与凭据、模型 Provider 密钥、会话历史、已生成文件、工作区代码目录。这些需要在新环境重新配置或导入。
- **代码侧**：本次同时提交 PPT 助手相关修复（交付防护、生成文件链接回读、渲染纠错提示等），生产必须使用同一版本代码，否则行为不一致。

## 2. 员工清单

| 数字员工 | 本地 ID | 工作区 | 类型 | 最大迭代 | 技能 | 工具数 | 主要知识库 |
|---|---|---|---|---|---|---|---|
| PPT文件助手 | 2125566995466153986 | Default | react | 40 | deck-studio | 9 |  |
| SRM-需求梳理员工 | 2129867674695335938 | SRM | plan_execute | 10 | claude-code(ACP), make_plan, writing-plans | 5 | SRM-代码资产 |
| SRM-构建验证员工 | 2129864152096538625 | SRM | plan_execute | 10 | claude-code(ACP), systematic-debugging, test-driven-development | 7 | SRM-代码资产 |
| SRM-代码评审员工 | 2125430451359014913 | SRM | react | 10 | claude-code(ACP), requesting-code-review, systematic-debugging | 6 | SRM-代码资产 |
| SRM-AI编码员工 | 2125430450541125633 | SRM | react | 10 | claude-code(ACP), test-driven-development, subagent-driven-development | 9 | SRM-代码资产 |
| SRM-方案设计员工 | 2125430449781956610 | SRM | plan_execute | 10 | claude-code(ACP), plan, writing-plans | 5 | SRM-代码资产 |
| SRM-运维助手员工 | 2125430448565608449 | SRM | plan_execute | 10 | claude-code(ACP), sql_query | 7 | SRM-代码资产 |
| TMS-需求梳理员工 | 2125430453682659329 | TMS | plan_execute | 10 |  | 0 | TMS-代码资产 |
| WMS-方案设计员工 | 2125430459277860865 | WMS | plan_execute | 10 |  | 0 | WMS-代码资产 |

> 说明：PPT 文件助手 `max_iterations=40`，其余员工为 `10`；所有员工 `model_name` 为空，使用全局默认模型。

### 2.1 工作流清单

| 工作流 | 本地 ID | 工作区 | 最新版本 | 依赖员工 |
|---|---|---|---|---|
| SRM 需求开发流程 | 2129859180256571393 | SRM | revision 5（`2129899064279269378`） | 需求梳理、方案设计、AI编码、构建验证、代码评审（按 agentId 引用） |

配套脚本：[2026-12-10_workflow_prod.mysql.sql](./sql/2026-12-10_workflow_prod.mysql.sql)

> 工作流图形中通过 `agentId` 引用 SRM 员工。员工迁移脚本保留了本地员工 ID，因此工作流可直接复用；**必须先执行员工脚本，再执行工作流脚本**。仅迁移最新已发布版本，历史 revision 与运行记录不迁移。

## 3. 依赖项清单

| 依赖 | 本地现值 | 生产要求 |
|---|---|---|
| 工作区 | `default`、`srm`、`tms`、`wms` | 必须存在同名 slug；SQL 按 slug 解析 |
| 内置技能 | `deck-studio`、`plan`、`make_plan`、`sql_query`、`writing-plans`、`systematic-debugging`、`test-driven-development`、`requesting-code-review`、`subagent-driven-development` | 随代码发布，应用首次启动后自动入库；SQL 按技能名绑定 |
| ACP 端点 | `claude-code`（ID `9100002`） | 必须启用并配置 `CLAUDE_CODE_EXECUTABLE`（指向实际 claude 可执行文件完整路径），且 `node`/`npx` 可用 |
| MCP Server | `srm生产只读`（本地 ID `2127978819192942593`） | 需先创建数据源与 MCP Server；ID 不同则修改 SQL 顶部 `@prod_mcp_server_id` |
| 数据源 | SRM 只读库（本地 ID `2125490701567127553`） | 生产需单独创建并填写生产连接串/账号；凭据不随 SQL 迁移 |
| 知识库 | `SRM-代码资产`、`SRM-需求`、`TMS-代码资产`、`TMS-需求`、`WMS-代码资产`、`WMS-需求` | 名称必须完全一致；文档正文需另行导入 |
| 模型 Provider | 全局默认模型 | 需具备工具调用能力；PPT 助手依赖 `write_file`/`render_html_deck`/`runSkillScript`/`send_file` |
| 工作流 | `SRM 需求开发流程`（revision 5） | 需先完成员工迁移；图形中 `agentId` 与员工 ID 一致 |
| 工作区目录 | SRM：`R:\project\AICoding\srm-clarify` | 生产填写实际代码目录；TMS/WMS 本地为空，生产按需配置 |

## 4. 生产迁移步骤

### 步骤 1：部署同一版本代码

1. 拉取本次提交（包含 PPT 助手修复与 `deck-studio` 技能更新）。
2. 构建并部署后端 JAR，确保应用成功启动一次：
   - Flyway 迁移执行到最新版本；
   - 内置技能（含 `deck-studio`）完成入库或文件系统注册。
3. 校验：`/api/v1/skills` 中能按名称查询到上述内置技能。

### 步骤 2：创建/确认工作区

在生产创建或确认以下工作区，**slug 必须一致**：

| slug | 名称 | base_path |
|---|---|---|
| `default` | Default | 默认工作区，可留空 |
| `srm` | SRM | 生产 SRM 代码目录 |
| `tms` | TMS | 生产 TMS 代码目录（可空） |
| `wms` | WMS | 生产 WMS 代码目录（可空） |

SQL 通过 `aiworker_workspace.slug` 解析工作区 ID，因此**生产工作区 ID 可以与本地不同**。

### 步骤 3：配置模型与密钥

1. 在“系统设置 → 模型 Provider”配置生产环境可用的 Provider。
2. 设置全局默认模型（本批员工 `model_name` 为空，会使用默认模型）。
3. 确认模型支持工具调用（PPT 助手、SRM 编码类员工强依赖）。

### 步骤 4：配置 ACP 端点（SRM 员工依赖）

1. 确认 `aiworker_acp_endpoint` 中存在 `claude-code`（ID `9100002`，Flyway 默认已种入）。
2. 在管理后台启用该端点，并设置环境变量：
   - `CLAUDE_CODE_EXECUTABLE`：claude 可执行文件完整路径；
   - 如使用 codex：`CODEX_PATH` 指向全局 `codex.cmd`。
3. 点击“测试连接”，确认能返回有效会话。

> SQL 中 ACP 绑定使用 `9100002` 的虚拟技能 ID；端点未启用时该绑定会被安全跳过，员工会缺少 `claude-code` 技能。

### 步骤 5：创建数据源与 MCP Server

1. 在生产创建 SRM 只读数据源，填写生产连接信息。
2. 创建 MCP Server（本地名称“srm生产只读”），工具需包含：
   - `describe_table`
   - `execute_sql`
   - `list_tables`
3. 记录生产 MCP Server ID：
   - 若与本地 `2127978819192942593` 一致，无需修改 SQL；
   - 若不一致，修改 SQL 第 23 行：`SET @prod_mcp_server_id := <生产ID>;`
4. SQL 会按 `CONCAT('mcp_', @prod_mcp_server_id, '_<tool>_<suffix>')` 生成工具名。

### 步骤 6：创建知识库

在生产对应工作区创建以下知识库，**名称必须一致**：

| 工作区 | 技能库/主要知识库 | 需求库 |
|---|---|---|
| SRM | `SRM-代码资产` | `SRM-需求` |
| TMS | `TMS-代码资产` | `TMS-需求` |
| WMS | `WMS-代码资产` | `WMS-需求` |

- SQL 只创建“员工—知识库”绑定，并设置 `primary_kb_id`；
- 知识库文档正文、索引、embedding 需通过平台导入功能另行迁移或重新构建。

### 步骤 7：执行 SQL

1. 备份：

```bash
mysqldump -h<host> -u<user> -p <db> \
  aiworker_agent aiworker_agent_skill aiworker_agent_tool aiworker_agent_wiki_kb \
  > agent_backup_20261210.sql
```

2. 执行：

```bash
# 1) 先迁移员工与绑定
mysql -h<host> -u<user> -p <db> < docs/deploy/sql/2026-12-10_agents_prod.mysql.sql
# 2) 再迁移工作流（图形中引用员工 ID）
mysql -h<host> -u<user> -p <db> < docs/deploy/sql/2026-12-10_workflow_prod.mysql.sql
```

3. 脚本首段会输出工作区解析结果，**任一为 NULL 时对应员工会被跳过**，请先补齐工作区再重跑。

4. 脚本末尾自带验收查询：员工列表、技能绑定、工具绑定、知识库绑定。

### 步骤 8：业务验收

| 场景 | 验收点 |
|---|---|
| 数字员工列表 | 9 个员工全部可见，名称/描述/图标正确，工作区归属正确 |
| PPT 文件助手 | 输入“生成一份 5 页 PPT”，单轮内完成 HTML → 渲染 → PPTX → `send_file`，收到下载链接 |
| PPT 文件助手 | 粘贴此前生成的 `/api/v1/files/generated/<id>` 链接并要求“据此生成 PPT”，应能读取文件而不是报无权限 |
| SRM 员工 | 技能包含 `claude-code` 及对应 superpowers 技能；工具包含 MCP 的 `describe_table`/`execute_sql`/`list_tables` |
| SRM 员工 | 知识库绑定为 `SRM-代码资产` + `SRM-需求`，主知识库为 `SRM-代码资产` |
| TMS/WMS 员工 | 知识库绑定与主知识库正确 |
| 工作流 | “SRM 需求开发流程”可见，最新版本为 revision 5，包含 6 个步骤与 1 个审批节点 |
| 权限 | 工作区成员可看到对应员工；跨工作区不可见 |

## 5. SQL 设计说明

- **幂等**：员工按 `(workspace_id, name)` 判重；技能/工具/知识库绑定按各自唯一键 `ON DUPLICATE KEY UPDATE`。
- **名称解析**：
  - 技能：`aiworker_skill.name`，优先 `builtin`，再按 `id` 取一条；
  - 知识库：`aiworker_wiki_knowledge_base` 按 `(workspace_id, name)`；
  - 工作区：`aiworker_workspace.slug`。
- **不覆盖生产配置的内容**：`creator_user_id` 保持 NULL（由生产管理员后续分配）；模型密钥、数据源凭据不在 SQL 中。
- **员工 ID**：优先复用本地 ID；若生产已存在同名员工，则 `INSERT` 跳过、`UPDATE` 按名称同步配置，不会改动生产既有 ID。

## 6. 未迁移内容与限制

| 内容 | 处理方式 |
|---|---|
| 会话历史、消息、运行记录 | 不迁移；生产从空会话开始 |
| 工作流历史 revision 与运行记录 | 只迁移最新已发布版本（revision 5）；历史版本、运行实例、暂停点与产物不迁移 |
| 已生成 PPT/文档/图片 | 不迁移；需要时重新生成 |
| 知识库文档与索引 | 不迁移；使用平台导入或重建索引 |
| 数据源连接与密码 | 不迁移；生产重新创建 |
| 模型 Provider 与 API Key | 不迁移；生产重新配置（受 `AIWORKER_SECRET_KEY` 加密） |
| 工作区代码目录 | 不迁移；生产填写实际路径并确保运行用户有读写权限 |
| 员工头像/图标文件 | 本批员工仅 PPT 助手使用 emoji 图标，无文件依赖 |

## 7. 回滚

1. 删除迁移产生的绑定：

```sql
DELETE FROM aiworker_agent_skill
WHERE agent_id IN (SELECT id FROM aiworker_agent WHERE name IN (...9 个员工名...));

DELETE FROM aiworker_agent_tool
WHERE agent_id IN (SELECT id FROM aiworker_agent WHERE name IN (...9 个员工名...));

DELETE FROM aiworker_agent_wiki_kb
WHERE agent_id IN (SELECT id FROM aiworker_agent WHERE name IN (...9 个员工名...));
```

2. 删除员工（或改为软删除）：

```sql
UPDATE aiworker_agent SET deleted = 1, update_time = NOW()
WHERE name IN (...9 个员工名...);
```

3. 删除工作流（含版本）：

```sql
DELETE FROM aiworker_workflow_revision
WHERE workflow_id IN (SELECT id FROM aiworker_workflow WHERE name = 'SRM 需求开发流程');

DELETE FROM aiworker_workflow WHERE name = 'SRM 需求开发流程';
```

4. 需要完整回退时，使用步骤 7 的备份恢复上述 4 张表。

## 8. 本次随代码提交的相关修复

| 文件 | 作用 |
|---|---|
| `ReasoningNode.java` | 交付防护按“本轮已交付成品”判断；识别“重写全文”类未执行预告；修复驼峰工具名匹配 |
| `ReadFileTool.java` / `DocumentExtractTool.java` / `GeneratedFileUrlResolver.java` | 支持读取 `/api/v1/files/generated/<id>` 生成文件链接 |
| `deck-studio/SKILL.md` | 默认直接生成；渲染报错一次合并修复；每片写 1–2 页 |
| `ToolLoopGuard.java` / `WorkspacePathGuard.java` | 渲染工具重复调用误判、UNC 路径边界兼容 |
| `deck-studio/scripts/build_html_deck.py` / `extract_html_deck.js` | 构建路径与溢出错误提示修复 |

## 9. 待确认事项

1. 生产数据库类型是否为 MySQL 8.x；如为 Kingbase/H2，需要把 `ON DUPLICATE KEY UPDATE`、`UUID_SHORT()` 改写为对应方言。
2. 生产 MCP Server ID 是否与本地一致；不一致时务必先改 SQL 变量。
3. 生产 SRM/TMS/WMS 工作区 slug 是否已按上表创建。
4. 生产 claude-code ACP 端点是否已安装对应版本的 `claude` CLI。
                                                                                                                                                                                                                            