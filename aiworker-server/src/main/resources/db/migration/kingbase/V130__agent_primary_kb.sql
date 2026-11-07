-- V129: Store the per-agent primary wiki KB on aiworker_agent (KingbaseES).
--
-- Knowledge bases remain workspace-shared; this field only chooses the
-- default KB for wiki tools when no kbName/kbId is specified.

ALTER TABLE aiworker_agent ADD COLUMN IF NOT EXISTS primary_kb_id BIGINT DEFAULT NULL;
CREATE INDEX IF NOT EXISTS idx_agent_primary_kb ON aiworker_agent (primary_kb_id);

UPDATE aiworker_agent a
SET primary_kb_id = (
    SELECT kb.id
    FROM aiworker_wiki_knowledge_base kb
    WHERE kb.agent_id = a.id
      AND (kb.workspace_id IS NULL OR kb.workspace_id = a.workspace_id)
      AND kb.deleted = 0
    ORDER BY kb.update_time DESC
    LIMIT 1
)
WHERE a.primary_kb_id IS NULL
  AND EXISTS (
    SELECT 1
    FROM aiworker_wiki_knowledge_base kb
    WHERE kb.agent_id = a.id
      AND (kb.workspace_id IS NULL OR kb.workspace_id = a.workspace_id)
      AND kb.deleted = 0
  );
