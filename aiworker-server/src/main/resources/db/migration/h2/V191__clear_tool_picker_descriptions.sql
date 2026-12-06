-- Agent capability picker reads aiworker_tool.description as its subtitle.
-- Replace terse/broken one-liners with human-oriented "what / when / limits" text.

UPDATE aiworker_tool
SET description = '获取当前日期、时间、时区与时间戳。用于回答「现在几点/今天几号」、按时间筛选或生成带时间戳的文件名；不会修改系统时间。'
WHERE name = 'DateTimeTool';

UPDATE aiworker_tool
SET description = '联网搜索实时信息（新闻、价格、最新文档等训练截止后的内容）。当问题依赖最新外部信息、或站内知识库没有覆盖时使用；返回摘要与来源链接，信息权威性需自行判断。'
WHERE name = 'WebSearchTool';

UPDATE aiworker_tool
SET description = '列出当前会话派生出的子 Agent 会话（id、目标 Agent、状态、阶段）。用于多 Agent 协作中追踪已派生的子任务；需先用 DelegateAgentTool 派生，本工具不创建新会话。'
WHERE name = 'SessionListTool';

UPDATE aiworker_tool
SET description = '向已派生的子 Agent 会话继续追加消息，复用其上下文。用于追问、补充材料或让子 Agent 基于上次结果继续；需先用 SessionListTool 取得会话 id，本工具不会新建子 Agent。'
WHERE name = 'SessionSendTool';

UPDATE aiworker_tool
SET display_name = '数据源元数据', icon = '🗄',
    description = '列出可用数据源、表与字段元数据（list_datasources / list_tables / describe_table）。写 SQL 前先用它确认有哪些库和表；只读取元数据，不执行查询，也不修改数据。'
WHERE name = 'DatasourceTool';

UPDATE aiworker_tool
SET display_name = 'SQL 只读查询', icon = '📊',
    description = '对已确认的数据源执行只读 SQL（execute_sql，仅 SELECT 与只读 SHOW/DESCRIBE/EXPLAIN，自动 LIMIT 500、超时 30 秒）。用于用真实数据验证业务规则或排查问题；禁止 INSERT/UPDATE/DELETE/DDL 等任何写操作。'
WHERE name = 'SqlQueryTool';
