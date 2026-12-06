# HTML 精排 → 原生可编辑 PPTX 实施计划

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [x]`) syntax for tracking.

**Goal:** 让 deck-studio 默认生成精美 HTML，并将受约束的 HTML 幻灯片转换为原生可编辑 PPTX，同时保留旧模板链路。

**Architecture:** Java Playwright 负责本地 HTML 的逐页渲染、视觉校验和 DOM/计算样式提取，输出 manifest 与 PNG；独立 Python 构建器只消费 manifest，创建原生 PPT 对象。旧 build_deck.py 不改。

**Tech Stack:** Python 3、Java Playwright、python-pptx、Pillow、unittest

**Spec:** `docs/superpowers/specs/2026-12-04-html-first-ppt-design.md`

## Global Constraints

- 页数 6–40，输出 ≤20 MB。
- 禁止整页截图充当可编辑 PPTX。
- 禁止远程资源加载；图片必须本地化或使用 data URI。
- 文字、表格、图表、图片和基础形状必须原生可编辑。
- 契约错误必须失败并报告页码、元素和实际值。
- 保留旧 deck.json 模板构建链路。
- 不提交、不推送。

---

### Task 1: HTML 示例与失败测试

**Files:**
- Create: `aiworker-server/src/main/resources/skills/deck-studio/examples/report.html`
- Create: `aiworker-server/src/main/resources/skills/deck-studio/tests/test_html_deck.py`
- Create: `aiworker-server/src/test/java/com/aiworker/tool/builtin/HtmlDeckRenderToolTest.java`

**Interfaces:**
- Consumes: 无。
- Produces: 6 页 HTML fixture；`HtmlDeckRenderTool.render_html_deck(...)` 与 `build_html_deck.build(manifest_path, out_path)` 的测试契约。

- [x] 编写 6 页 HTML，覆盖 text/rect/line/image/table/chart 和备注。
- [x] 编写构建测试：页数、原生文本、原生表格、原生图表、图片对象、背景、备注、20MB 限制。
- [x] 编写拒绝测试：缺 manifest、页数错误、越界、溢出、远程图片、非法图表类型。
- [x] 编写浏览器测试：真实渲染示例得到 6 页 manifest 和 6 张 PNG。
- [x] 运行 Python 构建测试与 Java `HtmlDeckRenderToolTest`，确认因模块缺失而失败。

### Task 2: 浏览器渲染与元素提取

**Files:**
- Create: `aiworker-server/src/main/java/com/aiworker/tool/builtin/HtmlDeckRenderTool.java`
- Create: `aiworker-server/src/main/resources/skills/deck-studio/scripts/extract_html_deck.js`

**Interfaces:**
- Consumes: `examples/report.html`。
- Produces: `render_html_deck(filePath, outputDir, ctx)`；manifest 结构由设计文档定义。

- [x] 实现本地文件加载、1280×720 viewport、2× device scale。
- [x] 实现页面数、页面尺寸、目标页数校验。
- [x] 实现 `data-ppt` 元素遍历、相对坐标和计算样式提取。
- [x] 实现 text/rect/line/image/table/chart 数据提取。
- [x] 实现未标注可见文字/图片、元素越界、文字溢出、远程图片校验。
- [x] 实现逐页 PNG 和 manifest.json 输出。
- [x] 实现工具 JSON 返回，`ok=false` 时给出可操作错误。
- [x] 运行 Task 1 浏览器测试至通过。

### Task 3: 原生 PPTX 构建

**Files:**
- Create: `aiworker-server/src/main/resources/skills/deck-studio/scripts/build_html_deck.py`

**Interfaces:**
- Consumes: Task 2 manifest。
- Produces: `build(manifest_path: Path, out_path: Path) -> dict`。

- [x] 实现 manifest 结构和页数校验。
- [x] 实现 16:9 页面、背景、矩形、圆角矩形、直线。
- [x] 实现文本框样式、换行、字号、字重、颜色、对齐和垂直锚点。
- [x] 实现图片裁切填充。
- [x] 实现原生表格与表格样式。
- [x] 实现 column/bar/line/area/pie/doughnut 原生图表。
- [x] 实现演讲者备注、占位残留扫描和 20MB 校验。
- [x] 实现 CLI 构建入口 `--manifest`、`--out`，成功输出 JSON，失败输出 `ERROR:` 并返回 2。
- [x] 运行 Task 1 构建测试至通过。

### Task 4: 员工技能切换与兜底

**Files:**
- Modify: `aiworker-server/src/main/resources/skills/deck-studio/SKILL.md`
- Create: `aiworker-server/src/main/resources/skills/deck-studio/references/html-contract.md`

**Interfaces:**
- Consumes: Task 2/3 CLI。
- Produces: 员工默认 HTML 工作流和旧链路兜底说明。

- [x] 新增 HTML 组件契约文档。
- [x] 将默认流程改为内容规划 → HTML → render_html_deck → build_html_deck → preview → send_file。
- [x] 明确禁止任意 HTML 直接转换、远程图片、整页截图交付。
- [x] 保留 deck.json 模板链路及明确失败提示。
- [x] 更新员工配置示例和工具绑定说明。

### Task 5: 回归与真实产物验证

**Files:**
- Test: 全部 deck-studio Python 测试。
- Verify: 示例 HTML、manifest、PNG、PPTX。

- [x] 运行全部 deck-studio Python 测试。
- [x] 运行真实命令生成 6 页产物。
- [x] 用 python-pptx 检查对象类型、文本、图表、表格、备注和文件大小。
- [x] 运行既有 preview.py 导出 PPTX PNG（环境支持时）。
- [x] 检查 HTML PNG 与 PPTX PNG，记录差异。
- [x] 运行相关 Java 测试与 JDK21 增量编译。
- [x] 复核 git diff，确认无临时产物和敏感信息。
