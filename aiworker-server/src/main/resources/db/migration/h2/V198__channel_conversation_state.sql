-- V100: per-base channel conversation generation state.
--
-- See the MySQL copy for background. H2 dialect uses TIMESTAMP instead of
-- DATETIME(3); the primary key on base_id doubles as the lookup index.
CREATE TABLE IF NOT EXISTS aiworker_channel_conversation_state (
    base_id            VARCHAR(191) NOT NULL PRIMARY KEY,
    generation         INT          NOT NULL DEFAULT 0,
    last_activity_time TIMESTAMP,
    create_time        TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    update_time        TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP
);