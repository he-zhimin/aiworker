-- V200: aiworker_plan.conversation_id was added in V155 as VARCHAR(64) and
-- missed the V171 widening applied to aiworker_conversation / aiworker_message.
-- Channel-scoped ids ({channelType}:{channelId}:{sender|chat}) can exceed 64
-- chars (observed: a 65-char Feishu group id), which made plan creation fail
-- with "Value too long" and surfaced as a bogus "任务分流失败" reply.

ALTER TABLE aiworker_plan ALTER COLUMN conversation_id SET DATA TYPE VARCHAR(128);
