CREATE TABLE IF NOT EXISTS aiworker_business_domain (
    id                BIGINT NOT NULL,
    name              VARCHAR(64) NOT NULL,
    slug              VARCHAR(64) NOT NULL,
    description       VARCHAR(512),
    workspace_id      BIGINT NOT NULL,
    code_kb_id        BIGINT,
    requirement_kb_id BIGINT,
    git_repo_url      VARCHAR(512),
    base_branch       VARCHAR(128),
    concurrency       INT DEFAULT 1,
    unit_price_per_m  DECIMAL(12,4),
    enabled           TINYINT DEFAULT 1,
    create_time       TIMESTAMP,
    update_time       TIMESTAMP,
    deleted           TINYINT DEFAULT 0,
    PRIMARY KEY (id)
);
CREATE UNIQUE INDEX IF NOT EXISTS uk_aiworker_business_domain_slug ON aiworker_business_domain (slug);