-- See the H2 file for context. MODIFY COLUMN restates the whole definition;
-- aiworker_plan.conversation_id is nullable (added in V155 without NOT NULL).

ALTER TABLE aiworker_plan MODIFY COLUMN conversation_id VARCHAR(128) NULL;
