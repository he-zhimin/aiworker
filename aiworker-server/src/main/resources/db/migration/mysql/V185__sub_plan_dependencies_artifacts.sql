-- ============================================================================
-- V185 · SubPlan 步骤依赖与结构化产物（MySQL 8.0+）
--
-- P0-2 步骤一：给计划步骤引入"依赖 + 产物"两个概念，支撑跨步骤的数据传递。
-- MySQL 8.0 不支持 `ADD COLUMN IF NOT EXISTS`，存在性检查走 INFORMATION_SCHEMA
-- + prepared statement（同一套 V156 范式）。
-- ============================================================================
SET @dep_exists := (
    SELECT COUNT(*) FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE()
      AND TABLE_NAME = 'aiworker_sub_plan'
      AND COLUMN_NAME = 'dependencies'
);
SET @dep_ddl := IF(@dep_exists = 0,
    'ALTER TABLE aiworker_sub_plan ADD COLUMN dependencies TEXT NULL',
    'SELECT 1');
PREPARE dep_stmt FROM @dep_ddl;
EXECUTE dep_stmt;
DEALLOCATE PREPARE dep_stmt;

SET @art_exists := (
    SELECT COUNT(*) FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE()
      AND TABLE_NAME = 'aiworker_sub_plan'
      AND COLUMN_NAME = 'output_artifacts'
);
SET @art_ddl := IF(@art_exists = 0,
    'ALTER TABLE aiworker_sub_plan ADD COLUMN output_artifacts TEXT NULL',
    'SELECT 1');
PREPARE art_stmt FROM @art_ddl;
EXECUTE art_stmt;
DEALLOCATE PREPARE art_stmt;

-- 回滚：
-- ALTER TABLE aiworker_sub_plan DROP COLUMN IF EXISTS output_artifacts;
-- ALTER TABLE aiworker_sub_plan DROP COLUMN IF EXISTS dependencies;