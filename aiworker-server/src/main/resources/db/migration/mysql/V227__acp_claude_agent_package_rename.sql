-- V227 (MySQL): migrate the builtin claude-code ACP endpoint to the non-deprecated package.
-- See h2/V227__acp_claude_agent_package_rename.sql for rationale. Repoints
-- args_json from the deprecated @zed-industries scope to @agentclientprotocol.
UPDATE aiworker_acp_endpoint
SET args_json = '["-y","@agentclientprotocol/claude-agent-acp"]',
    update_time = NOW()
WHERE name = 'claude-code'
  AND builtin = TRUE;