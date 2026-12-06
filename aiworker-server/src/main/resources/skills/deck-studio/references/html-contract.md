# HTML 幻灯片组件契约

`deck-studio` 的 HTML 不是普通网页，而是可转换的 16:9 幻灯片源文件。只有符合本契约的内容才能转换为原生可编辑 PPTX。

## 1. 页面骨架

```html
<!doctype html>
<html lang="zh-CN">
<head>
  <meta charset="utf-8">
  <style>
    * { box-sizing: border-box; }
    html, body { margin: 0; padding: 0; }
    .slide { position: relative; width: 1280px; height: 720px; overflow: hidden; }
  </style>
</head>
<body data-page-target="6">
  <section class="slide" data-notes="可选演讲者备注">
    <!-- 每页元素 -->
  </section>
</body>
</html>
```

- 每页必须是 `section.slide`，精确为 1280×720。
- `body[data-page-target]` 是目标页数，6–40，必须等于 `section.slide` 数量。
- 使用绝对定位或普通文档流均可，渲染器按浏览器最终位置导出。
- 页面 JavaScript 会被禁用；不要用 JS 生成内容或图表。
- 不使用 iframe、SVG、canvas、video、伪元素内容、CSS transform、渐变或图片背景。

## 2. 元素类型

每个可见内容元素必须标注 `data-ppt`。布局容器可以不加，但不能直接包含未标注的文字、图片、SVG、背景或边框；`data-ppt` 元素之间不允许嵌套，需要叠放时改为并列绝对定位。

| 类型 | 示例 | 说明 |
|---|---|---|
| 文本 | `<div data-ppt="text" style="...">标题</div>` | 导出原生文本框 |
| 矩形 | `<div data-ppt="rect" style="..."></div>` | 实色背景、圆角、边框 |
| 直线 | `<div data-ppt="line" style="width:600px;height:3px;background:#4C81B7"></div>` | 导出原生线条 |
| 图片 | `<img data-ppt="image" src="images/a.png" style="...">` | 导出独立图片对象 |
| 表格 | `<table data-ppt="table" style="...">...</table>` | 导出原生表格 |
| 图表 | `<div data-ppt="chart" data-chart='{...}' style="...">...</div>` | 导出原生 PowerPoint 图表 |

### 文本

必须设置明确的 `width`、`height`、`font-size`、`line-height`、`color`、`font-weight` 和 `text-align`。容器高度必须容纳渲染后的文字，否则渲染器报“文字溢出”。中文推荐每行 18–32 字，标题 40–64px，正文 20–26px。只允许纯文本和 `<br>` 换行；行内字体、颜色、斜体等混排需拆成多个并列 `text` 元素，否则渲染器拒绝转换。

### 矩形与直线

只支持实色背景。圆角通过 `border-radius` 导出为圆角矩形；边框通过 `border` 导出。渐变、阴影、图片背景不支持。

### 图片

只能使用工作区内的本地相对路径、`file:` URI 或 PNG/JPEG `data:image/...;base64,...`。禁止 `http://`、`https://`、`//` 和 SVG data URI。节点必须是 `<img data-ppt="image">`，不能使用 `div` 或 CSS 背景；图片必须加载成功且 `naturalWidth/naturalHeight > 0`，否则拒绝导出。导出时按容器比例居中裁切，类似 CSS `object-fit: cover`。

### 表格

使用标准 `table/thead/tbody/tr/th/td`。每行单元格数必须一致。表头建议使用 `th`，并通过内联样式或 CSS 设置背景色、文字色、字号和对齐。单元格透明时继承所在行的背景；列宽和行高按浏览器最终渲染尺寸导出。

### 图表

`data-chart` 必须是合法 JSON：

```json
{
  "type": "column",
  "title": "季度交付量",
  "categories": ["Q1", "Q2", "Q3"],
  "series": [
    {"name": "计划交付", "values": [40, 55, 70]},
    {"name": "实际交付", "values": [42, 58, 76]}
  ]
}
```

- `type` 可选：`column`、`bar`、`line`、`area`、`pie`、`doughnut`。
- 每个系列的数值数量必须等于分类数量，允许负数。
- 饼图和环形图只允许一个系列。
- HTML 容器内可以放纯 CSS 图形作为浏览器预览，但真正的图表数据以 `data-chart` 为准。
- 不使用 ECharts 或其他依赖页面 JavaScript 的图表库。

## 3. 推荐视觉规范

- 画布：1280×720；安全边距 56–72px。
- 默认企业蓝：`#132D86`（主色）、`#4C81B7`（强调）、`#A2B9CC`（辅助）、`#F5F8FC`（浅底）、`#26364D`（正文）。
- 字体：`Microsoft YaHei`、`Noto Sans CJK SC`、`OPPOSans` 或系统黑体。
- 标题 44–64px，正文 20–26px，图表标签 16–20px。
- 每页只表达一个核心结论；用 KPI 卡、表格或图表承载证据。
- 相邻页面不要使用完全相同的布局；至少混用三种内容版式。
- 封面与每个章节页至少一张图；全篇图片页 ≥ `max(2, ceil(页数/3))`，禁止全篇无图。
- 至少一套 4 色品牌层次、一个深色页（RGB 通道和 < 360），至少 `ceil(页数/2)` 的页面使用品牌色或深色层次；禁止相邻纯白底。
- 可复用配图位于 `examples/html-assets/`：`abstract-brand.png`、`network.jpg`、`growth.png`。远程链接不可用，先下载为工作区本地文件。

## 4. 完整最小示例

见 `examples/report.html`。该示例包含 6 页，覆盖全部六种元素类型和双系列图表。

## 5. 转换命令

先调用 Java 工具 `HtmlDeckRenderTool` 的 `render_html_deck`：

```json
{"filePath":"decks/report.html","outputDir":"decks/report_html"}
```

返回：

```json
{"ok":true,"manifest":".../report_html/manifest.json","previewDir":".../report_html","slides":6}
```

再执行技能脚本：

```json
{"skillName":"deck-studio","scriptPath":"scripts/build_html_deck.py","args":["--manifest","<manifest 绝对路径>","--out","decks/report.pptx"],"timeoutSeconds":180}
```

最后用 `scripts/preview.py` 导出 PPTX PNG，与 `report_html/slide-*.png` 对照。

## 6. 失败原则

- 不把整页截图当作可编辑 PPTX 交付。
- 不静默忽略未标注元素、溢出、越界或远程资源。
- 修复 HTML 后重跑渲染和构建，最多 3 次。
- 用户明确选择模板模式或 HTML 链路无法满足时，才使用旧 `deck.json → build_deck.py` 兜底，并明确说明版式来源不同。
