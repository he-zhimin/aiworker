-- V100: per-base channel conversation generation state.
--
-- See the MySQL copy for background. Kingbase/PostgreSQL dialect.
CREATE TABLE IF NOT EXISTS aiworker_channel_conversation_state (
    base_id            VARCHAR(191) NOT NULL PRIMARY KEY,
    generation         INT          NOT NULL DEFAULT 0,
    last_activity_time TIMESTAMP(3),
    create_time        TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    update_time        TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP
);