-- V199: code project profiles (business-domain scoped) + agent -> domain link.
--
-- Replaces the former global single-project assumption (one repo, Maven,
-- JDK 8, GitLab, branch dev) with per-domain project profiles. A domain may
-- own several repositories; the resolve order is:
--   tool project slug -> domain default project -> actionable error.
--
-- Environment facts (paths, hosts, toolchains) live only in rows of this
-- table, never in repository defaults.
CREATE TABLE IF NOT EXISTS aiworker_code_project (
    id                    BIGINT       NOT NULL PRIMARY KEY,
    business_domain_id    BIGINT       NOT NULL,
    name                  VARCHAR(128) NOT NULL,
    slug                  VARCHAR(64)  NOT NULL,
    is_default            TINYINT      NOT NULL DEFAULT 0,
    local_path            VARCHAR(512) DEFAULT NULL,
    repo_url              VARCHAR(512) DEFAULT NULL,
    vcs                   VARCHAR(16)  NOT NULL DEFAULT 'git',
    default_branch        VARCHAR(128) DEFAULT NULL,
    provider              VARCHAR(32)  NOT NULL DEFAULT 'none',
    provider_api_base     VARCHAR(512) DEFAULT NULL,
    provider_project_ref  VARCHAR(191) DEFAULT NULL,
    build_system          VARCHAR(32)  NOT NULL DEFAULT 'none',
    build_command         VARCHAR(512) DEFAULT NULL,
    test_command          VARCHAR(512) DEFAULT NULL,
    toolchain_home        VARCHAR(512) DEFAULT NULL,
    java_home             VARCHAR(512) DEFAULT NULL,
    node_home             VARCHAR(512) DEFAULT NULL,
    env_json              VARCHAR(4000) DEFAULT NULL,
    timeout_secs          INT          NOT NULL DEFAULT 600,
    enabled               TINYINT      NOT NULL DEFAULT 1,
    deleted               TINYINT      NOT NULL DEFAULT 0,
    create_time           DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    update_time           DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    UNIQUE KEY uk_code_project_domain_slug (business_domain_id, slug),
    KEY idx_code_project_domain (business_domain_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_unicode_ci
  COMMENT = 'Business-domain scoped code project profiles (repo, toolchain, PR provider).';

-- Link employees to their business domain so tools can resolve the default
-- project. Idempotent: checks INFORMATION_SCHEMA before ADD COLUMN.
SET @col_exists := (
    SELECT COUNT(*) FROM INFORMATION_SCHEMA.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE()
      AND TABLE_NAME = 'aiworker_agent'
      AND COLUMN_NAME = 'business_domain_id'
);
SET @stmt := IF(@col_exists = 0,
    'ALTER TABLE aiworker_agent ADD COLUMN business_domain_id BIGINT DEFAULT NULL',
    'SELECT 1');
PREPARE s FROM @stmt; EXECUTE s; DEALLOCATE PREPARE s;
