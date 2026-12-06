# HTML 精排 → 原生可编辑 PPTX 设计

**日期：** 2026-12-04  
**状态：** 已确认，实施中  
**关联：** `docs/superpowers/specs/2026-11-26-ppt-agent-design.md`

## 1. 目标

将「PPT 设计师」的默认生成链路改为：

```text
内容与页数规划 → 精美 HTML 幻灯片 → 浏览器逐页渲染/元素提取 → 原生可编辑 PPTX → 对照预览 → 交付
```

HTML 是视觉设计介质，不是整页截图介质。PPTX 中的文字、图片、表格、图表和基础形状必须是原生对象。

## 2. 兼容与边界

- 保留 `scripts/build_deck.py` 的 `deck.json → 模板克隆 PPTX` 路径，作为转换失败或用户明确要求模板模式时的兜底。
- 新增链路不修改既有模板和 `layouts.json`。
- 新链路页数仍为 6–40，输出不超过 20 MB。
- 不支持任意 HTML/CSS 的通用无损转换。模型只能使用文档化的幻灯片组件契约。
- 不加载远程 HTML 资源，避免渲染时产生不受控网络请求；图片必须先下载到工作区，或使用 data URI。
- 不提交、不推送；用户未授权这些 Git 操作。

## 3. 组件契约

HTML 使用 1280×720 的画布，每页一个 `section.slide`。`body[data-page-target]` 声明目标页数。

可导出元素通过 `data-ppt` 标识：

| 类型 | 必备数据 | PPTX 对象 |
|---|---|---|
| `text` | 文本、颜色、字号、字重、对齐 | 原生文本框 |
| `rect` | 背景色、圆角、边框 | 原生矩形/圆角矩形 |
| `line` | 背景色、高度或宽度 | 原生直线 |
| `image` | 本地或 data URI `src` | 独立图片对象 |
| `table` | 标准 `table/tr/td/th` | 原生表格 |
| `chart` | `data-chart` JSON | 原生 PowerPoint 图表 |

`data-chart` 结构：

```json
{
  "type": "column|bar|line|area|pie|doughnut",
  "title": "可选标题",
  "categories": ["一月", "二月"],
  "series": [{"name": "交付量", "values": [12, 18]}]
}
```

渲染器从浏览器获取元素相对页面的位置、计算样式、文本、表格和图表数据。位置按 96 px/in 映射到 13.333×7.5 英寸幻灯片。

以下情况明确失败，不静默降级为截图：页数不符、页面尺寸错误、元素越界、文字溢出、缺少 `data-ppt` 的可见文字/图片/背景/边框、嵌套 `data-ppt`、文本行内混排、远程图片、不支持的图表类型、非法颜色或尺寸。表格单元格透明时继承行背景，列宽和行高按浏览器最终尺寸导出；图表允许负数。

## 4. 模块职责

### `HtmlDeckRenderTool` + `scripts/extract_html_deck.js`

- 复用生产环境已有的 Java Playwright，避免为 Docker 新增 Python Playwright 与浏览器包。
- 以禁用页面 JavaScript 的方式打开本地 HTML，并拦截 HTTP(S) 资源请求。
- 校验页面与元素契约。
- 导出 `manifest.json`：页面尺寸、背景、备注、有序元素、计算样式和资源路径。
- 导出每页 2× PNG，供视觉对照。
- 工具返回 JSON 摘要，`ok=false` 表示失败。

### `scripts/build_html_deck.py`

- 读取 manifest，创建 16:9 PPTX。
- 按 DOM 顺序创建原生形状、文本框、图片、表格和图表。
- 应用背景、颜色、字号、字重、对齐和表格样式。
- 图片按容器裁切填充。
- 校验页数、元素边界、输出大小和占位残留。
- 输出 JSON 摘要。

### `examples/report.html`

- 6 页完整示例，覆盖封面、要点、数据图表、表格、图片/形状和结尾。
- 作为员工学习组件契约和真实构建验收的输入。

### `SKILL.md`

- 默认流程改为 HTML 精排。
- 明确组件限制、资源本地化、预览对照和旧链路兜底。
- 员工工具绑定新增 `HtmlDeckRenderTool`，并保留 `runSkillScript`、`send_file`、`web_search`、`write_file` 等既有能力。

## 5. 数据流与失败处理

1. 模型先确定页数、事实和大纲，再写 HTML；不得编造数据。
2. 渲染脚本先校验再输出 manifest 和 PNG。失败信息必须包含页码、元素标识和实际值。
3. 构建脚本只消费 manifest，不重新猜测 DOM 或 CSS。
4. HTML 预览与 PPTX 预览并列交付；PPTX 预览继续使用既有 `preview.py`。
5. HTML 链路失败时，明确告知原因；用户可选择修正 HTML，或使用旧 `deck.json` 模板链路。不得把截图式 PPTX 当作可编辑成品交付。

## 6. 验收标准

- 6 页示例真实生成 HTML、manifest、PNG 和 PPTX。
- PPTX 可被 `python-pptx` 重新打开，页数和顺序正确。
- 文字为文本框、表格为原生表格、图表为原生图表、图片为独立图片对象。
- 文本、图表数据、表格单元格与 HTML 一致。
- 页数错误、文字溢出、元素越界、远程图片和不支持类型均被拒绝。
- 旧 `tests/test_build_deck.py` 全部通过，证明兜底链路未受影响。
- 相关 Java 测试和增量编译通过。
- 最终 PPTX 不超过 20 MB。
