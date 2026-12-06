-- V199: code project profiles (business-domain scoped) + agent -> domain link.
--
-- See the MySQL copy for background. H2 dialect: TIMESTAMP instead of
-- DATETIME(3); unique key declared as a separate index.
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
    create_time           TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    update_time           TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE UNIQUE INDEX IF NOT EXISTS uk_code_project_domain_slug
    ON aiworker_code_project (business_domain_id, slug);

CREATE INDEX IF NOT EXISTS idx_code_project_domain
    ON aiworker_code_project (business_domain_id);

ALTER TABLE aiworker_agent ADD COLUMN IF NOT EXISTS business_domain_id BIGINT DEFAULT NULL;
