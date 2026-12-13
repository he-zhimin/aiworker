-- V227: migrate the builtin claude-code ACP endpoint to the non-deprecated package.
--
-- The upstream Zed ACP package was renamed @zed-industries/claude-agent-acp
-- (deprecated on npm, latest 0.23.1) -> @agentclientprotocol/claude-agent-acp
-- (active, latest 0.115.1). Same project (author "Zed Industries", same
-- repo), new org scope. V68 seeded the builtin row with the old name, so
-- `npx -y @zed-industries/claude-agent-acp` now resolves to nothing on hosts
-- that installed the renamed package: the child process exits before the
-- ACP handshake, surfacing "ACP process exited before responding".
--
-- Repoint args_json in place. Keyed on name so reruns stay idempotent and
-- never touch user-created rows.
UPDATE aiworker_acp_endpoint
SET args_json = '["-y","@agentclientprotocol/claude-agent-acp"]',
    update_time = NOW()
WHERE name = 'claude-code'
  AND builtin = TRUE;