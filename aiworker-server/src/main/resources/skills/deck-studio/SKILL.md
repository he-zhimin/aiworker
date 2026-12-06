---
name: deck-studio
version: 2.0.0
description: "Build a polished HTML slide deck, then convert it into a native editable PowerPoint (.pptx). Use whenever the user asks for 演示文稿 / 幻灯片 / PPT / 汇报材料 with good visual design. Default flow: HTML → browser manifest → editable PPTX → preview."
dependencies:
  commands:
    - python
  tools:
    - HtmlDeckRenderTool
    - runSkillScript
    - send_file
    - web_search
    - write_file
platforms:
  - windows
---

# Deck Studio

先设计精美的 HTML 幻灯片，再转换为**原生可编辑** PPTX。文字是文本框，表格是原生表格，图表是原生图表，图片是独立对象；禁止把整页截图当作成品。

## 何时使用

- 用户要做工作汇报、年度总结、方案/路演/提案、培训/分享等演示文稿。
- 用户希望版式更精美、更有设计感，同时要求 PowerPoint 内可继续编辑。

## 必读契约

开始写 HTML 前，读取 `references/html-contract.md` 和 `examples/report.html`。HTML 不是普通网页，必须使用 1280×720 的 `section.slide` 与 `data-ppt` 组件。

## 默认交付流程（必须按顺序）

1. **确认约束**：场景、听众、页数、语言、品牌色。页数范围 6–40；用户指定就写进 `body[data-page-target]`，未指定先按内容结构规划并告知用户。
2. **先定页数再写内容**：封面 1、结尾 1、目录 1（≥2 个章节时）、章节页按需，再分配内容页。内容多就合并同主题卡片，内容少就补充真实案例或数据，**不允许注水补页**。
3. **收集事实与配图**：需要外部信息时用 `web_search`。禁止编造数字、客户名、引用。图片先下载到工作区 `decks/<slug>/images/`；HTML 只使用本地相对路径、`file:` URI 或 PNG/JPEG `data:image/...;base64,...`，禁止 `http(s)://`、`//` 和 SVG data URI（远程链接在渲染环境不可用）。
4. **先做视觉规划再写 HTML**：每页先指定「深/浅背景 + 主色/强调色 + 图片/图表/表格 + 版式」，避免写完文字才补图。封面与每个章节页至少一张图；全篇图片页数不少于 `max(2, ceil(页数/3))`。内容页用图片、图表或表格提供证据，禁止全篇无图。
5. **写 HTML**：用 `write_file` 写工作区相对路径，如 `decks/<slug>/report.html`。记住返回的绝对路径。每页一个核心结论，交替使用全幅视觉、左右分栏、KPI 卡、表格、图表和图片，不要连续复制同一布局。
6. **检查构建依赖**：执行 `python -c "import pptx, PIL"`；若失败，先执行 `python -m pip install python-pptx Pillow`，不要生成半成品。
7. **渲染与校验**：调用 `HtmlDeckRenderTool` 的 `render_html_deck`，传入 `filePath` 和 `outputDir`。成功返回 `{ok:true,manifest,previewDir,slides}`；失败返回 `{ok:false,error}`，错误会指出页码、元素和实际值。修正 HTML 后重跑，最多 3 次。图片必须是 `<img data-ppt="image">`，并确认浏览器已加载且 `naturalWidth/naturalHeight > 0`。
8. **构建可编辑 PPTX**：

```json
{"skillName":"deck-studio","scriptPath":"scripts/build_html_deck.py","args":["--manifest","<render 返回的 manifest 绝对路径>","--out","decks/<slug>/report.pptx"],"timeoutSeconds":180}
```

   成功时 stdout 是 JSON，`output` 是 PPTX 绝对路径，`slides` 是页数，`sizeMB` 是文件大小。脚本会再次校验页数、边界、颜色、图片、图表数据和 20MB 上限。
9. **预览对照**：
```json
{"skillName":"deck-studio","scriptPath":"scripts/preview.py","args":["--pptx","<build 返回的 output>"],"timeoutSeconds":180}
```

   将 PPTX 导出的 `sheet-*.png` 与 HTML 渲染的 `slide-*.png` 对照，重点检查字体替换、换行、图表图例、表格行高和图片裁切。PPTX 预览失败不阻塞交付，但必须说明“当前环境无法生成 PPTX 预览”。
10. **交付**：用 `send_file` 发送 PPTX 的 `output` 绝对路径，并保留下载 URL。需要用户确认设计时，同时发送 HTML 预览 `sheet-*.png` 或 `slide-*.png`。
11. **不要**调用 `image_analyze` 分析服务器文件预览；它只能读取用户上传到会话里的图片。

## HTML 设计规则

- 只使用契约允许的 `text/rect/line/image/table/chart` 六类元素。
- 所有可见文字、图片、SVG、canvas 都必须位于 `data-ppt` 元素内；布局容器不能直接承载未标注内容。
- 不用页面 JavaScript、伪元素内容、transform、渐变、阴影、iframe 或远程资源。
- 文本容器高度必须足够；渲染器发现 `scrollHeight > clientHeight` 会直接失败。
- 图表数据放 `data-chart` JSON，支持 `column/bar/line/area/pie/doughnut`；HTML 内用纯 CSS 图形做预览。
- 默认企业蓝：`#132D86/#4C81B7/#A2B9CC`，浅底 `#F5F8FC`，正文 `#26364D`。
- 标题建议 44–64px，正文 20–26px；安全边距 56–72px。
- 每页一个结论，证据优先用图表和表格；长段落拆成要点。

## 配图与视觉质量硬标准（不通过即重做）

### 配图配额

- 封面至少 1 张图；每个章节页至少 1 张图。图片必须表达场景、结构或趋势，不用无关装饰图。
- 全篇至少 2 个图片页，且图片页数 ≥ `ceil(页数/3)`；禁止全篇无图。
- 优先复用技能内置 `examples/html-assets/abstract-brand.png`（封面/抽象业务）、`network.jpg`（协同/系统）、`growth.png`（增长/流程）。可复制到工作区后按主题改色或组合；需要真实场景时再下载有权使用的本地图片。
- 只接受 `<img data-ppt="image" src="...">`。src 只允许工作区相对路径、`file:` URI、PNG/JPEG data URI；禁止 div 冒充图片、CSS 背景图、远程链接和 SVG data URI。设置 `alt`、明确宽高和 `object-fit:cover`。

### 色彩与版式

- 每套至少 4 种颜色：深色主色、强调色、辅助色、浅底/正文色；不得只换文字颜色而保留全白背景。
- 至少 1 个深色页（RGB 通道和 < 360），通常用于封面或章节页；至少 `ceil(页数/2)` 的页面使用品牌色或深色层次。
- 禁止相邻页均为纯白背景；纯白页必须穿插浅色底、深色页或品牌色块。
- 至少 3 种元素布局（如文字+图片、文字+图表、文字+表格）；相邻页不能复制同一布局。
- 图片占比建议为页面面积的 20%–50%；正文与图片不重叠，标题区保持干净。

### 构建前验收

构建脚本输出 `visualQuality`：`slides/imagePages/chartPages/tablePages/darkPages/richColorPages/uniqueColors/layoutTypes/consecutiveWhitePages`。以下任一条件不通过即拒绝构建：

1. 全篇纯白底且无图片、图表。
2. 存在连续纯白底。
3. 图片页少于 `max(2, ceil(slides/3))`。
4. 深色页为 0、全篇颜色少于 4、品牌色页少于 `ceil(slides/2)` 或布局少于 3 种。

渲染后必须逐页查看 `slide-*.png`，检查图片出现且清晰、色彩有层次、无重叠/溢出，再构建；PPTX 导出后再次对照预览。不得用截图式 PPT 绕过门禁。

## 旧模板链路（仅兜底）

只有用户明确要求“使用原来的稳重蓝模板”，或 HTML 链路修复 3 次后仍无法满足时，才使用旧链路。不得把旧链路产物说成 HTML 精排版。

旧链路为 `deck.json → scripts/build_deck.py → 模板克隆 PPTX`，继续支持 cover/toc/section/points4/themes4/chart/ending/bullets/table/stats。页数 6–40，图表只支持单系列，文字放不下时会按 1.0→0.92→0.84→0.76 自动缩字。

旧链路调用：

```json
{"skillName":"deck-studio","scriptPath":"scripts/build_deck.py","args":["--deck","<deck.json 绝对路径>"],"timeoutSeconds":180}
```

`deck.json` 结构：

```json
{
  "meta": {"title":"2026 年度工作汇报","scenario":"report","pageTarget":9,"accent":"#132D86"},
  "slides": [
    {"archetype":"cover","year":"2026","title":"2026年度工作汇报","author":"汇报人：张三","logo":"AIWorker"},
    {"archetype":"toc","items":[{"title":"年度回顾","desc":"目标与关键结果"},{"title":"重点举措","desc":"流程与机制建设"},{"title":"后续计划","desc":"目标与资源"}]},
    {"archetype":"section","number":"01","title":"年度回顾","subtitle":"2026.01 — 2026.11"},
    {"archetype":"points4","header":"核心成果","subheader":"KEY RESULTS","items":[{"title":"交付效率","sub":"EFFICIENCY"},{"title":"质量改善","sub":"QUALITY"},{"title":"客户成功","sub":"SUCCESS"},{"title":"组织能力","sub":"CAPABILITY"}]},
    {"archetype":"chart","title":"关键指标趋势","chart":{"title":"月度交付量","categories":["1月","2月","3月"],"series":[{"name":"交付量","values":[72,78,86]}]}},
    {"archetype":"bullets","header":"年度重点举措","items":[{"title":"流程自动化","desc":"减少重复审批"},{"title":"质量看板","desc":"按周跟踪一次通过率"},{"title":"知识归档","desc":"复盘进入知识库"},{"title":"风险跟踪","desc":"关键物料滚动更新"}]},
    {"archetype":"table","header":"重点事项","columns":["事项","负责人","状态"],"rows":[["流程自动化","张三","进行中"],["质量看板","李四","已上线"],["知识归档","王五","待排期"]]},
    {"archetype":"stats","header":"核心指标","items":[{"value":"1,280","label":"交付总量"},{"value":"98.6%","label":"按期率"},{"value":"3.2%","label":"一次不通过率"}],"footnote":"数据口径：2026 年 1–11 月"},
    {"archetype":"ending","title":"感谢聆听","subtitle":"2026 年度工作汇报","author":"汇报人：张三","logo":"AIWorker"}
  ]
}
```

## 失败处理

- `页数不符`：调整 `data-page-target` 或页面数量，固定页也计数。
- `文字溢出`：缩小字号、增加容器高度或删减文字，不要用 `overflow:hidden` 掩盖。
- `越界`：调整 `left/top/width/height`，所有元素必须在 1280×720 内。
- `未标注 data-ppt`：给可见内容补类型，或移到已标注元素内部。
- `远程图片/远程资源`：先下载到工作区，再改相对路径。
- `图表类型/数据不一致`：修正 `data-chart`；饼图只允许一个系列。
- `超过 20 MB`：压缩图片或减少大图，不降低 PPTX 可编辑性。
- HTML 链路失败时先修 HTML；不要未经说明改用截图或旧模板。

## 员工配置（管理员一次性设置）

创建或更新「PPT 设计师」数字员工：

1. 技能页勾选 `deck-studio`。
2. 工具页勾选：`HtmlDeckRenderTool`、`runSkillScript`、`send_file`、`web_search`、`write_file`。
3. 系统提示词：你是 HTML-first PPT 设计师。先确认场景、听众与页数，再规划每页深/浅节奏、品牌色和配图；封面/章节至少一张图，全篇图片页 ≥ max(2, ceil(页数/3))，禁止连续白底和全篇无图，至少一套 4 色品牌层次、一个深色页、三种布局。按 HTML 组件契约写 `report.html`，使用 `<img>` 与本地相对路径/file URI/PNG-JPEG data URI，禁止远程图片和 SVG data URI；先调用 `HtmlDeckRenderTool` 渲染并逐页自检预览，再构建原生可编辑 PPTX，导出 PPTX 预览对照后交付。禁止编造数据，禁止 deck.json 默认流程，禁止截图式 PPT。
4. 修改技能或工具绑定后需要重启后端生效。

技能依赖检查只检查工具是否注册，不代表员工已绑定；两边都要勾选。
