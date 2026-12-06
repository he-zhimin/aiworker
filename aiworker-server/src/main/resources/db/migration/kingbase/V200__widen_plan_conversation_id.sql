-- See the H2 file for context. KingbaseES (PostgreSQL-compatible) uses
-- ALTER COLUMN ... TYPE; the column stays nullable.

ALTER TABLE aiworker_plan ALTER COLUMN conversation_id TYPE VARCHAR(128);
