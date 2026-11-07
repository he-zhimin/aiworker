-- ============================================================================
-- V183 · 业务域表 aiworker_business_domain（KingbaseES）
--
-- 为什么是 V183 而不是 V181：
--   h2 / mysql 在 V181 建这张表，但 Kingbase 迁移树当时漏了该文件。
--   若现在补一个版本号低于已应用最大版本（V182）的迁移，Flyway 会判定为
--   out-of-order 并忽略它，已经迁移过的库反而拿不到这张表；而
--   validateOnMigrate 默认开启时还会直接报错阻断启动。
--   因此这里取大于当前最大版本号的 V183，fresh 库与已迁移库都能按序应用。
--
-- 与 H2 版本同构：
--   - 时间列用 TIMESTAMP（不用 mysql 的 DATETIME）
--   - enabled / deleted 用 SMALLINT：BusinessDomainEntity 里两者都是
--     Integer（1/0），Kingbase 没有 TINYINT，且不应改成 BOOLEAN
--   - 索引写在表外的 CREATE INDEX IF NOT EXISTS，不用 mysql 的表内 KEY
-- ============================================================================

CREATE TABLE IF NOT EXISTS aiworker_business_domain (
    id                BIGINT PRIMARY KEY,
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
    enabled           SMALLINT DEFAULT 1,
    create_time       TIMESTAMP,
    update_time       TIMESTAMP,
    deleted           SMALLINT DEFAULT 0
);

CREATE UNIQUE INDEX IF NOT EXISTS uk_aiworker_business_domain_slug ON aiworker_business_domain (slug);

-- 回滚：
-- DROP INDEX IF EXISTS uk_aiworker_business_domain_slug;
-- DROP TABLE IF EXISTS aiworker_business_domain;