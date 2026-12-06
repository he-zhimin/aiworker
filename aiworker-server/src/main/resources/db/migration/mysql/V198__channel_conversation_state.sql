-- V100: per-base channel conversation generation state.
--
-- Channel conversation ids used to be fully deterministic
-- ({channelType}:{channelId}:{chatId|senderId}), so "/new" could only clear
-- messages in place and an idle chat resumed with the same context forever.
-- This table stores, per base id, the auto-increment generation suffix and
-- the last inbound activity used by the idle auto-new-session check.
--
-- active id = base_id when generation = 0, otherwise base_id || '~' || generation
--
-- Rows are written only by ChannelConversationRotation; the table is not
-- consulted by conversation/message queries.
CREATE TABLE IF NOT EXISTS aiworker_channel_conversation_state (
    base_id            VARCHAR(191) NOT NULL PRIMARY KEY,
    generation         INT          NOT NULL DEFAULT 0,
    last_activity_time DATETIME(3),
    create_time        DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    update_time        DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_unicode_ci
  COMMENT = 'Channel conversation generation state for /new and idle auto-new-session.';