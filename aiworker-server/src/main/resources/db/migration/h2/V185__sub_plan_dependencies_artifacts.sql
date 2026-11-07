-- ============================================================================
-- V185 · SubPlan 步骤依赖与结构化产物（H2）
--
-- P0-2 步骤一：给计划步骤引入"依赖 + 产物"两个概念，支撑跨步骤的数据传递。
--
--   dependencies       TEXT  JSON 数组，如 [0,2]，表示本步骤逻辑上依赖 step_index
--                      0、2 的产物。顺序执行下由上游填充为"前序所有步骤"；预留
--                      未来非顺序依赖。
--   output_artifacts   TEXT  JSON 对象，如 {"file":"build/app.jar","stats":42}，
--                      本步骤执行完成的结构化产物，供下游步骤取用。
--
-- 两者均为可空 TEXT，避免破坏既有行；JSON 序列化/反序列化在 service 层完成
-- （沿用 FieldStrategy.ALWAYS 保证空值也可回写/清空）。
-- ============================================================================
ALTER TABLE aiworker_sub_plan ADD COLUMN IF NOT EXISTS dependencies      TEXT;
ALTER TABLE aiworker_sub_plan ADD COLUMN IF NOT EXISTS output_artifacts  TEXT;

-- 回滚：
-- ALTER TABLE aiworker_sub_plan DROP COLUMN IF EXISTS output_artifacts;
-- ALTER TABLE aiworker_sub_plan DROP COLUMN IF EXISTS dependencies;