# 场景配置与硬编码清障

本文说明 AIWorker 如何把「场景专属值」（内网 GitLab、构建机路径、本机 JDK/Maven、目标分支）从仓库默认配置中剥离，改为部署时按**业务域 → 代码项目档案**配置。

## 原则

1. **仓库默认配置不含环境事实**：不出现内网 IP、主机名、盘符路径、个人安装目录。
2. **缺失即报错，不静默回落**：`git_ops`、`build_check` 在解析不到项目档案时返回可读错误，不会回落到任何内置主机或本机路径。
3. **测试与开发库隔离**：单元/集成测试固定使用内存 H2（`aiworker-server/pom.xml` 的 surefire `systemPropertyVariables`），不读写开发者本机 `./data/aiworker`。

## 代码项目档案（aiworker_code_project）

全局的 `ai-coding.<domain>.*`（单一仓库 + Maven + JDK8 + GitLab + 写死分支）已删除。
仓库、构建系统、工具链与 PR 平台现在挂在**业务域**下的**代码项目档案**上；一个业务域可挂多个仓库（例如前后端分开建两条）。

| 字段 | 说明 |
|---|---|
| `business_domain_id` | 归属业务域（必填） |
| `name` / `slug` / `is_default` | 展示名、工具引用名（`project` 参数用）、该域默认项目 |
| `local_path` | 服务端可见的仓库工作副本目录 |
| `repo_url` / `vcs` | `git` / `none` |
| `default_branch` | 基线分支，取代写死的 `dev` |
| `provider` / `provider_api_base` / `provider_project_ref` | `gitlab` / `github` / `gitea` / `none`；`project_ref` 为数字 id 或 `group/repo` |
| `build_system` | `maven` / `gradle` / `npm` / `pnpm` / `yarn` / `dotnet` / `custom` / `none` |
| `build_command` / `test_command` | 命令模板，支持 `{repo}` `{module}` `{action}` `{options}` 占位（按空格分词，不经过 shell） |
| `toolchain_home` / `java_home` / `node_home` | 工具链目录；未配置时用 PATH 中的同名可执行文件 |
| `env_json` | 额外环境变量（JSON 对象） |
| `timeout_secs` | 构建/测试超时，取代写死的 600s / 10min |
| `enabled` / `deleted` | 停用与软删 |

### 工具如何解析项目

1. 工具入参 `project=<slug>`（可选）；
2. 未传时取**员工所属业务域**的 `is_default=1` 项目；
3. 都没有则返回可读错误（员工未关联业务域 / 域内无默认项目 / slug 不存在 / 项目已停用）。

员工通过 `aiworker_agent.business_domain_id` 关联业务域；`POST /api/v1/business-domains/provision` 建域时会自动写入，并在提供 `codeDir` / `gitRepoUrl` 时种一条 `slug=default` 的默认项目。

### 配置方式

- REST：`/api/v1/code-projects`（`GET ?businessDomainId=`、`POST`、`PUT /{id}`、`DELETE /{id}`）。
- 建域时一并生成默认项目：`POST /api/v1/business-domains/provision`，请求体含 `codeDir`、`gitRepoUrl`、`baseBranch`。
- 存量库/演示环境可直接导入示例：`docs/examples/code-project-profiles.sql`（**按需导入**，默认种子 `db/data-*.sql` 不预置业务域与项目）。

### 构建系统与命令

| build_system | compile 默认命令 | test 默认命令 |
|---|---|---|
| `maven` | `mvn compile [-pl <module>]`（有多模块 wrapper 时优先 `mvnw`） | `mvn test ...` |
| `gradle` | `gradle compileJava`（优先 `gradlew`） | `gradle test` |
| `npm` | `npm run build` | `npm test` |
| `pnpm` / `yarn` | `<tool> build` | `<tool> test` |
| `dotnet` | `dotnet build [<module>]`（toolchain_home 可选） | `dotnet test [<module>]` |
| `custom` | 必须配置 `build_command` | 必须配置 `test_command` |
| `none` | 报错，提示配置 build_system 或命令 | 同左 |

### 渠道 API Base URL 覆盖（代理/灰度/私有化部署）

所有渠道 API 域名集中在 `ChannelApiUrls`。可通过 JVM 系统属性或环境变量覆盖：

| 环境变量 | 默认值 | 用途 |
|---|---|---|
| `AIWORKER_CHANNEL_API_FEISHU` | `https://open.feishu.cn` | 飞书开放平台 |
| `AIWORKER_CHANNEL_API_LARK` | `https://open.larksuite.com` | Lark 开放平台 |
| `AIWORKER_CHANNEL_API_DINGTALK_OAPI` | `https://oapi.dingtalk.com` | 钉钉旧版 OAPI |
| `AIWORKER_CHANNEL_API_DINGTALK_API` | `https://api.dingtalk.com` | 钉钉新版 API |
| `AIWORKER_CHANNEL_API_WEIXIN` | `https://ilinkai.weixin.qq.com` | 微信 iLink |
| `AIWORKER_CHANNEL_API_WEIXIN_CDN` | `https://novac2c.cdn.weixin.qq.com/c2c` | 微信 CDN |
| `AIWORKER_CHANNEL_API_QQ` | `https://api.sgroup.qq.com` | QQ 频道 |
| `AIWORKER_CHANNEL_API_TELEGRAM` | `https://api.telegram.org` | Telegram |
| `AIWORKER_CHANNEL_API_DISCORD` | `https://discord.com` | Discord |
| `AIWORKER_CHANNEL_API_WECOM_CARD_ACTION` | `https://aiworker.vip` | 企微卡片默认跳转 |

对应 JVM 系统属性格式为 `-Daiworker.channel.api.<key>=...`（如 `-Daiworker.channel.api.feishu=...`）。

`build_command` / `test_command` 模板示例：

```text
mvn -B -pl {module} -DskipTests {action}
gradlew :{module}:build
node scripts/build.js --repo {repo} {options}
```

### PR / MR 平台

| provider | 端点 | 令牌头 |
|---|---|---|
| `gitlab` | `{provider_api_base}/api/v4/projects/{ref}/merge_requests` | `PRIVATE-TOKEN` |
| `github` | `{provider_api_base:-https://api.github.com}/repos/{ref}/pulls` | `Authorization: Bearer` |
| `gitea` | `{provider_api_base}/api/v1/repos/{ref}/pulls` | `Authorization: token` |
| `none` | 不创建，工具返回可读错误 | — |

令牌解析优先级：代码项目的「仓库凭证」（`aiworker_code_project.git_token_cipher`，AES 密文，界面只写不回显）→ `AIWORKER_PR_TOKEN_PROJECT_<projectId>` → `AIWORKER_PR_TOKEN_WS_<workspaceId>` → `AIWORKER_PR_TOKEN`。旧变量 `AIWORKER_GITLAB_TOKEN` 不再读取，请迁移到项目凭证或 `AIWORKER_PR_TOKEN`。

clone 与 `git_ops` 的 fetch/push 使用同一份项目凭证，env 兜底顺序为 `AIWORKER_GIT_TOKEN_PROJECT_<projectId>` → `AIWORKER_GIT_TOKEN_WS_<workspaceId>` → `AIWORKER_GIT_TOKEN`。令牌不写日志或命令行参数；git 错误信息经脱敏后返回。

仓库凭证的加密密钥来自 `AIWORKER_CREDENTIAL_ENCRYPT_KEY`，未设置时回落到 `AIWORKER_DATASOURCE_ENCRYPT_KEY`；至少 16 个字符，未配置时界面保存凭证会返回明确错误，不会静默写入明文或弱密钥密文。连接探测超时由 `AIWORKER_CODE_PROJECT_CONNECTION_TIMEOUT_SECONDS` 控制（默认 15 秒）。

### 从旧配置迁移

旧版本的 `ai-coding.<domain>.*` / `AI_CODING_<DOMAIN>_*` 已不再读取，按下表改写为项目档案字段：

| 旧值 | 新字段 |
|---|---|
| `gitlab-url` | `provider_api_base`（provider=`gitlab`） |
| `project-id` | `provider_project_ref` |
| `repo-dir` | `local_path` |
| `base-branch` | `default_branch` |
| `mvn.home` | `toolchain_home` |
| `mvn.jdk8-home` | `java_home` |
| `build-tool-timeout-secs` | `timeout_secs` |
| `AIWORKER_GITLAB_TOKEN` | `AIWORKER_PR_TOKEN` |

## 密钥主密钥（Provider API Key 等）

Provider 的 API Key 落库为 AES-256-GCM 密文（前缀 `enc:v1:`），主密钥来源按优先级：

| 来源 | 说明 |
|---|---|
| 环境变量 `AIWORKER_SECRET_KEY` | 推荐。至少 16 个字符；显式配置但过短会拒绝启动。 |
| 配置项 `aiworker.datasource.encrypt-key` | 兼容既有部署（数据源密码、Skill 密钥也用同一把钥匙），未显式设置时回落到内置默认值并打 WARN。 |

- 轮换主密钥后，旧密文无法解密：读取该 Provider 时报错并提示重新填写 Key（不会泄露密文）；数据库里的历史明文（如种子数据）读取时按明文返回，下一次保存自动加密。
- 接口只回显 Key 的后 4 位（`********1234`）；日志与异常信息不包含 Key 明文或密文。
- 列宽迁移：`V197__model_provider_api_key_ciphertext.sql`（h2/mysql/kingbase）把 `api_key` 放宽到 1024，仅列变更、不迁移历史值。

## 脚本

- `build_backend.sh` / `run_backend.sh`：以脚本所在目录为仓库根，JDK 21 从 `AIWORKER_JAVA_HOME` 或 `JAVA_HOME` 读取；缺失时立即失败并提示。
- `dev.ps1`：`AIWORKER_JAVA_HOME`（必需）、`AIWORKER_MAVEN_HOME`（可选，缺省用 PATH 中的 `mvn`）、`AIWORKER_LOG_DIR`（默认仓库下 `logs/`）、`AIWORKER_NPM_CACHE`（可选）。

## 卫生检查

`ConfigHygieneTest` 会扫描 `aiworker-server/src/main/resources/application*.yml`：

- 禁止 RFC1918 私网地址（`10/8`、`172.16/12`、`192.168/16`）；
- 禁止 Windows 盘符绝对路径（形如 `盘符:/...`）。

注释中的示例也不会豁免——示例请使用文档保留地址（如 `203.0.113.0/24`）。
