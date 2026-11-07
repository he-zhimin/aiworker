-- ============================================================================
-- V185 · SubPlan 步骤依赖与结构化产物（KingbaseES）
--
-- P0-2 步骤一：给计划步骤引入"依赖 + 产物"两个概念，支撑跨步骤的数据传递。
-- 与 H2 版本同构：ADD COLUMN IF NOT EXISTS（KingbaseES 兼容 PostgreSQL）。
-- ============================================================================
ALTER TABLE aiworker_sub_plan ADD COLUMN IF NOT EXISTS dependencies      TEXT;
ALTER TABLE aiworker_sub_plan ADD COLUMN IF NOT EXISTS output_artifacts  TEXT;

-- 回滚：
-- ALTER TABLE aiworker_sub_plan DROP COLUMN IF EXISTS output_artifacts;
-- ALTER TABLE aiworker_sub_plan DROP COLUMN IF EXISTS dependencies;