# Changelog

本文件记录 AIWorker 本仓库（`feat/ai-coding-pipeline` 之后的 AI-Coding 产品线）的变更。
AIWorker 为重命名后的产品线，更名前的完整历史见上游仓库。

格式参考 [Keep a Changelog](https://keepachangelog.com/zh-CN/1.1.0/)，
版本号遵循仓库的 `<revision>`（当前 `2.1.0-SNAPSHOT`）。

维护约定：每次发布前把 `Unreleased` 段落并入对应版本号；条目写"为什么"而不只是"改了什么"。

---

## Unreleased

### Fixed

- **kingbase 迁移树缺业务域表**：`db/migration/kingbase/` 少了 `aiworker_business_domain` 的建表迁移
  （h2 / mysql 有、kingbase 没有），导致 KingbaseES / PostgreSQL 部署缺表。新增
  `V183__business_domain.sql` —— 刻意用**高于当前最大版本号**的 V183 而非补 V181：
  补低版本号会被 Flyway 判定为 out-of-order 并忽略，已迁移的库反而拿不到表。
- **`pnpm build` / `pnpm lint` 无法执行**：两者都依赖 `../scripts/check-snowflake-precision.sh`，
  而该文件在仓库中不存在且从未被 git 跟踪。改用跨平台的
  `aiworker-ui/scripts/check-snowflake-precision.mjs`（不再依赖 bash）。
- **Flyway 静默改写迁移历史**：`FlywayRepairConfig` 在每次启动时无条件调用 `repair()`，
  会悄悄"修好"已应用迁移的 checksum；`application-{postgres,kingbase}.yml` 同时写着
  `validate-on-migrate: false`。两者叠加会把真实的迁移不一致彻底吞掉。现在默认严格校验、
  校验失败阻断启动，`repair()` 只在显式设置 `aiworker.flyway.auto-repair=true` 时执行。
- **axios 拦截器丢失后端业务错误码**：非 200 响应被包成 `new Error(msg)`，调用方无法按
  `code` 分支，只能去匹配提示文案。改为把 `data.code` 挂到 Error 上。

### Security

- **docker compose 强制 `JWT_SECRET`**：原为 `${JWT_SECRET:-}`，留空会让容器用
  `application.yml` 里的内置默认密钥（公开可知）签发 JWT。改为 `${JWT_SECRET:?...}`，
  缺失即拒绝启动，与同文件既有的 `DB_PASSWORD` 写法对齐。

### Added

- `CHANGELOG.md`（本文件）。
- `aiworker-ui/scripts/check-snowflake-precision.mjs`：雪花 ID 精度检查，从上游引入。
- `aiworker-ui/vitest.config.ts` 补 `plugins: [vue()]`，使 `.vue` 文件可被测试转换。
  注意：**挂载组件还需要 `@vue/test-utils`，本仓库尚未依赖它**，现有 14 个测试都是纯逻辑测试。

### Changed

- **⚠️ 破坏性：wiki 相关环境变量改名** 统一为 `aiworker_WIKI_*`
  （`ALLOWED_SOURCE_ROOTS` / `WATCHER_ENABLED` / `WATCHER_INTERVAL_MS`），
  与仓库既有的 `aiworker_CORS_ALLOWED_ORIGINS`、`aiworker_BROWSER_*` 命名约定对齐。
  **已有 `.env` 的部署必须同步改名**，否则白名单不生效。
  方向上是 fail-closed（空白名单 → 拒绝所有目录扫描），不会意外放开扫描。
  注意 `aiworker.wiki.*` 是 Spring 属性名（`WikiProperties` 的 `@ConfigurationProperties` 前缀），
  本次**未**改动；DB 表前缀 `aiworker_` 也未改动。
- 为 `application-kingbase.yml` 与默认 `application.yml` 补上 `allowed-source-roots` /
  `watcher-*` 的显式环境变量绑定。这不是可选项：改成 `aiworker_` 前缀后 Spring 的
  relaxed binding 不再能把 `aiworker_WIKI_*` 映射到 `aiworker.wiki.*`，缺绑定会让
  Kingbase 部署无法用环境变量配置白名单，而它 `require-allowed-roots: true`，
  结果是所有目录扫描被拒。默认 profile 仍按原设计保持 `require-allowed-roots` 为 false。

### Known issues

- `aiworker-ui` 有 5 个既有测试失败（`product-cards.test.ts` 3 个、`streaming-render.test.ts` 2 个），
  断言仍在期待旧的 mermaid 区块标记。与上述改动无关，改前改后失败数一致。
- `aiworker-desktop/` 已从 Maven reactor 移除，但目录与 39 个文件仍在版本控制中（详见
  提交 `258205c`）。要么真正删除，要么说明保留原因。

---

## 2.1.0-SNAPSHOT — In development

### Added

- **统一任务看板投影**（`c51f4c1`）：新增 `com.aiworker.taskboard` 投影层
  （controller / job / model / repository / service / source），只读派生数据，
  写穿透投影 + 定时对账回补，不改动 `team_task` / `workflow_execution` /
  `trigger_execution` / `conversation` 四张源表；新增 V182 迁移建
  `aiworker_task_board_item`。控制台侧新增 TaskBoard / Account 视图、NavSearch、
  品牌数字员工 3D 组件。
- **业务域开通**（`f9995c4`）：workspace + 知识库 + 员工 + 业务域行的一次性开通。
- **审批链透传 `resourceType`**（`886ed04`）：资源类型贯穿工作流审批链。
- Git 操作工具测试（`4030b26`，WP1.3.2）。

### Fixed

- 飞书同步重连门控，以及团队子会话跨工作区归属错误（`5dcc69d`）。

### Changed

- 桌面端 `aiworker-desktop` 从 Maven reactor 移除，构建不再包含它（`258205c`）。
