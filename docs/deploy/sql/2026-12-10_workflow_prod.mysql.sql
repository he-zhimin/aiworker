-- ============================================================================
-- AIWorker 工作流生产迁移脚本（SRM 需求开发流程）
-- 目标库：MySQL 8.x
-- 生成时间：2026-12-10
--
-- 依赖：
--   1) 先执行 2026-12-10_agents_prod.mysql.sql（员工 ID 与图形中的 agentId 一致）
--   2) 已存在 srm 工作区（按 slug 解析）
--   3) 已启用 claude-code ACP 端点与 SRM 相关 MCP Server
--
-- 说明：图中通过 agentId 引用 6 个 SRM 员工；员工脚本保留了本地 ID，因此可直接复用。
--       仅迁移最新已发布版本（revision=5），历史版本不迁移。
-- ============================================================================

SET NAMES utf8mb4;

SET @ws_srm := (SELECT id FROM aiworker_workspace WHERE slug='srm' AND deleted=0 LIMIT 1);

-- 工作流主体
INSERT INTO aiworker_workflow
    (id, workspace_id, name, description, enabled, draft_json, draft_schema_version,
     draft_updated_by, draft_updated_at, latest_revision_id, created_by, create_time, update_time, deleted)
SELECT
    2129859180256571393, @ws_srm, 'SRM 需求开发流程', 'SRM 业务域需求开发流程：需求分析、方案设计、前后端一体编码、构建验证、代码评审。', 1, NULL, NULL, NULL, NULL, 2129899064279269378, NULL, NOW(), NOW(), 0
FROM DUAL
WHERE @ws_srm IS NOT NULL
  AND NOT EXISTS (SELECT 1 FROM aiworker_workflow WHERE workspace_id=@ws_srm AND name='SRM 需求开发流程' AND deleted=0);

-- 已存在同名工作流时，仅同步描述与启用状态，不覆盖生产已发布版本
UPDATE aiworker_workflow SET
    description='SRM 业务域需求开发流程：需求分析、方案设计、前后端一体编码、构建验证、代码评审。', enabled=1, update_time=NOW()
WHERE workspace_id=@ws_srm AND name='SRM 需求开发流程' AND deleted=0;

-- 最新已发布版本（revision=5）
INSERT INTO aiworker_workflow_revision
    (id, workflow_id, revision, graph_json, schema_version, published_note, published_by, create_time)
SELECT
    2129899064279269378, 2129859180256571393, 5, '{"schemaVersion":"1.0","inputs":[{"name":"requirement","type":"text"},{"name":"repository","type":"text"},{"name":"branch","type":"text"},{"name":"sourceBranch","type":"text"},{"name":"testBranch","type":"text"},{"name":"targetBranch","type":"text"}],"steps":[{"name":"requirement_analysis","agentName":"SRM-需求梳理员工","agentId":"2129867674695335938","mode":{"type":"sequential"},"timeoutSecs":900,"promptTemplate":"请作为 SRM 需求梳理员工，把以下需求整理为结构化需求说明，包含背景、范围、非目标、验收标准、风险和需要确认的问题。\\\\n\\\\n需求：\\\\n{{ inputs.requirement }}\\\\n\\\\n分支策略：需求分支 {{ inputs.branch }} 必须从源分支 {{ inputs.sourceBranch }} 创建；若 sourceBranch 为空，默认用 prd。不同仓库的源分支可能叫 main，按输入为准。","outputVar":"requirement_spec","outputContentType":"text"},{"name":"solution_design","agentName":"SRM-方案设计员工","agentId":"2125430449781956610","mode":{"type":"sequential"},"timeoutSecs":900,"promptTemplate":"基于需求说明输出 SRM 可执行技术方案，包含改动文件、接口、数据、页面、测试、分支与回滚。后端为 Java 8 / Maven，构建命令使用 package。\\n\\n需求说明：\\n{{ outputs.requirement_spec }}","outputVar":"design_doc","outputContentType":"text"},{"name":"implementation","agentName":"SRM-AI编码员工","agentId":"2125430450541125633","mode":{"type":"sequential"},"timeoutSecs":1800,"promptTemplate":"在授权 SRM 仓库 {{ inputs.repository }} 的需求分支 {{ inputs.branch }} 上，由同一名 AI 编码员工前后端一起完成改动并自测。\\\\n\\\\n分支策略：需求分支从 {{ inputs.sourceBranch }} 创建；只向需求分支提交；禁止向 sourceBranch、{{ inputs.testBranch }}、{{ inputs.targetBranch }} 提交或推送；不同仓库测试分支可能是 dev / test / uat，按输入为准。测试分支由人工合并后用于测试。\\\\n后端改动用 Maven package 验证，前端改动用项目构建命令验证。完成后输出改动文件、前后端关键改动、构建结果和自测结果。\\\\n\\\\n需求说明：\\\\n{{ outputs.requirement_spec }}\\\\n\\\\n技术方案：\\\\n{{ outputs.design_doc }}","outputVar":"implementation","outputContentType":"text"},{"name":"verify_build","agentName":"SRM-构建验证员工","agentId":"2129864152096538625","mode":{"type":"sequential"},"timeoutSecs":1800,"promptTemplate":"核验本次 SRM 需求分支的真实改动，并在合并到测试分支 {{ inputs.testBranch }} 后验证。检查当前分支、git status、git diff、后端 Maven package、前端构建和测试。记录真实退出码与关键日志，不得把失败报告为成功。禁止向 sourceBranch / targetBranch 写入。测试分支可能是 dev / test / uat，按输入为准。\\\\n\\\\n编码交付物：\\\\n{{ outputs.implementation }}","outputVar":"verification_report","outputContentType":"text"},{"name":"code_review","agentName":"SRM-代码评审员工","agentId":"2125430451359014913","mode":{"type":"sequential"},"timeoutSecs":900,"promptTemplate":"评审本次 SRM 改动，重点检查需求覆盖、越权改动、空指针、SQL 注入、XSS、分支安全、构建与测试证据。确认改动仅来自需求分支，且拟合并到测试分支 {{ inputs.testBranch }} 后再人工审批合并到目标分支 {{ inputs.targetBranch }}。输出问题清单和是否允许进入人工 MR。\\\\n\\\\n验证报告：\\\\n{{ outputs.verification_report }}","outputVar":"review_report","outputContentType":"text"},{"name":"manual_approval","outputVar":"approval_result","mode":{"approvalMessage":"请人工审批：测试通过后是否允许合并到目标分支 {{ inputs.targetBranch }}","approvalKind":"release","approverChannels":["web"],"timeoutSecs":86400,"type":"await_approval"},"outputContentType":"text"}]}', '1.0', NULL, NULL, NOW()
FROM DUAL
WHERE EXISTS (SELECT 1 FROM aiworker_workflow WHERE id=2129859180256571393 AND workspace_id=@ws_srm)
  AND NOT EXISTS (SELECT 1 FROM aiworker_workflow_revision WHERE workflow_id=2129859180256571393 AND revision=5);

-- 若工作流主体是新建的，确保 latest_revision_id 指向最新版本
UPDATE aiworker_workflow SET
    latest_revision_id=2129899064279269378, update_time=NOW()
WHERE id=2129859180256571393 AND workspace_id=@ws_srm;

-- 验收
SELECT w.id, w.name, w.enabled, w.latest_revision_id, r.revision, LENGTH(r.graph_json) AS graph_bytes
FROM aiworker_workflow w
LEFT JOIN aiworker_workflow_revision r ON r.id=w.latest_revision_id
WHERE w.workspace_id=@ws_srm AND w.name='SRM 需求开发流程';

