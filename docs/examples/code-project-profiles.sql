-- 代码项目档案示例（按需导入，不进入默认种子）
--
-- 场景：一个业务域下挂前后端两个仓库。请替换 example.com、/srv/repos、
-- /opt/* 等占位值；任何真实内网地址、盘符路径都不应提交回仓库。
--
-- 方言：以下为 MySQL/MariaDB 写法；H2 用 MERGE INTO ... KEY (id)，
-- PostgreSQL/KingbaseES 用 INSERT ... ON CONFLICT (id) DO UPDATE，按需改写。
-- 若业务域已存在，删掉下面的 domain 段落，直接引用其 id 即可。

-- 1) 业务域（workspace_id 为必填；已有域可跳过）
INSERT INTO aiworker_business_domain
    (id, name, slug, description, workspace_id, git_repo_url, base_branch,
     concurrency, enabled, create_time, update_time, deleted)
VALUES
    (1000200001, '示例研发域', 'demo-coding', '示例：挂载代码项目档案的研发业务域',
     1, 'https://git.example.com/example/backend.git', 'main',
     1, 1, NOW(), NOW(), 0)
ON DUPLICATE KEY UPDATE name = VALUES(name), description = VALUES(description),
    update_time = VALUES(update_time);

-- 2) 默认后端项目（Maven + GitLab MR）
INSERT INTO aiworker_code_project
    (id, business_domain_id, name, slug, is_default, local_path, repo_url, vcs,
     default_branch, provider, provider_api_base, provider_project_ref,
     build_system, build_command, test_command,
     toolchain_home, java_home, node_home, env_json, timeout_secs,
     enabled, deleted, create_time, update_time)
VALUES
    (1000200002, 1000200001, '示例后端', 'backend', 1,
     '/srv/repos/backend', 'https://git.example.com/example/backend.git', 'git',
     'main', 'gitlab', 'https://gitlab.example.com', 'example/backend',
     'maven', NULL, NULL,
     '/opt/maven', '/opt/jdk-21', NULL, NULL, 900,
     1, 0, NOW(), NOW())
ON DUPLICATE KEY UPDATE name = VALUES(name), local_path = VALUES(local_path),
    repo_url = VALUES(repo_url), default_branch = VALUES(default_branch),
    provider = VALUES(provider), provider_api_base = VALUES(provider_api_base),
    provider_project_ref = VALUES(provider_project_ref),
    build_system = VALUES(build_system), toolchain_home = VALUES(toolchain_home),
    java_home = VALUES(java_home), timeout_secs = VALUES(timeout_secs),
    update_time = VALUES(update_time);

-- 3) 前端项目（pnpm，GitLab MR，非默认）
INSERT INTO aiworker_code_project
    (id, business_domain_id, name, slug, is_default, local_path, repo_url, vcs,
     default_branch, provider, provider_api_base, provider_project_ref,
     build_system, build_command, test_command,
     toolchain_home, java_home, node_home, env_json, timeout_secs,
     enabled, deleted, create_time, update_time)
VALUES
    (1000200003, 1000200001, '示例前端', 'web', 0,
     '/srv/repos/web', 'https://git.example.com/example/web.git', 'git',
     'main', 'gitlab', 'https://gitlab.example.com', 'example/web',
     'pnpm', NULL, NULL,
     NULL, NULL, '/opt/node-22', '{"NODE_OPTIONS":"--max-old-space-size=4096"}', 900,
     1, 0, NOW(), NOW())
ON DUPLICATE KEY UPDATE name = VALUES(name), local_path = VALUES(local_path),
    repo_url = VALUES(repo_url), default_branch = VALUES(default_branch),
    provider = VALUES(provider), provider_api_base = VALUES(provider_api_base),
    provider_project_ref = VALUES(provider_project_ref),
    build_system = VALUES(build_system), node_home = VALUES(node_home),
    env_json = VALUES(env_json), timeout_secs = VALUES(timeout_secs),
    update_time = VALUES(update_time);

-- 4) 把员工绑定到该业务域（工具据此解析默认项目）
-- UPDATE aiworker_agent SET business_domain_id = 1000200001 WHERE id = <agentId>;
