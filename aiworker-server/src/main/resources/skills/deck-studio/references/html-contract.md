# HTML 幻灯片组件契约

`deck-studio` 的 HTML 不是普通网页，而是可转换的 16:9 幻灯片源文件。只有符合本契约的内容才能转换为原生可编辑 PPTX。

## 1. 页面骨架

```html
<!doctype html>
<html lang="zh-CN">
<head>
  <meta charset="utf-8">
  <style>
    * { box-sizing: border-box; margin: 0; padding: 0; }
    html, body { margin: 0; padding: 0; }
    body { font-family: "Microsoft YaHei", "Noto Sans CJK SC", sans-serif; }
    .slide { position: relative; width: 1280px; height: 720px; overflow: hidden; }
  </style>
</head>
<body data-page-target="7">
  <section class="slide" style="background:#FFFFFF;">
    <!-- 每页元素 -->
  </section>
</body>
</html>
```

- 每页必须是 `section.slide`，精确 1280×720。
- 每个 `section.slide` 必须显式写 `style="background:<颜色>"` 或 `style="background:linear-gradient(...)"`；构建脚本按幻灯片自身背景判定底色与节奏，缺失会被判为透明底。
- `body[data-page-target]` 为 3–40 的整数，必须等于 `section.slide` 数量；用户指定页数时严格照办。
- 页面 JavaScript 被禁用；不使用 iframe、SVG、canvas、video、伪元素内容、`transform`、径向渐变、图片背景。

## 2. 元素类型

每个可见内容元素必须标注 `data-ppt`。布局容器可以不加，但不能直接包含未标注的文字、图片或可见背景；`data-ppt` 元素之间不允许嵌套，叠放时改为并列绝对定位。

| 类型 | 示例 | 说明 |
|---|---|---|
| 文本 | `<div data-ppt="text" style="...">标题</div>` | 导出原生文本框 |
| 矩形 | `<div data-ppt="rect" style="..."></div>` | 实色/渐变填充、圆角、边框、半透明 |
| 直线 | `<div data-ppt="line" style="width:600px;height:1px;background:#E3E9F1"></div>` | 导出原生细线 |
| 图片 | `<img data-ppt="image" src="images/a.png" style="...">` | 导出独立图片对象 |
| 表格 | `<table data-ppt="table" style="...">...</table>` | 导出原生表格（自动置为无样式、无网格） |
| 图表 | `<div data-ppt="chart" data-chart='{...}' style="...">...</div>` | 导出原生 PowerPoint 图表 |

### 能力说明（v5）

- **线性渐变**：`rect` 与 `section.slide` 支持 `linear-gradient(<角度>deg, 色标, 色标)` 或 `to right / to bottom`。**只支持恰好 2 个色标**，不支持 `transparent` 色标与径向渐变。角度会换算为 PowerPoint 渐变角度。
- **圆角**：`border-radius:8px`（卡片）/`10px`（编号方块）/`2px`（标题下划线）/`999px`（圆形与胶囊）。写 `999px` 会导出为胶囊或圆形。
- **边框**：`border:1px solid #E3E9F1` 导出为形状描边；描边宽度 ≥1px。
- **外阴影**：`box-shadow: 0 12px 32px rgba(23,23,64,0.10)` 导出为 PowerPoint 外阴影，本风格卡片默认使用。
- **半透明填充**：`background:rgba(255,255,255,0.10)` 导出为带 alpha 的形状填充，用于淡蓝面板上的步骤盒与图片遮罩。
- **文本垂直居中**：`display:flex;align-items:center` 的文本框导出为垂直居中；编号数字常用等高 `line-height` 居中。
- **图表配色**：`data-chart` 可带 `"colors":["#3F7CB8","#8FB6D8"]` 指定系列色。

### 红线：以下写法一律导致渲染失败

1. **`section.slide` 上不写 `data-ppt`**，只写 `class="slide"` 与 `style="background:..."`。
2. **不在布局容器上加 `data-ppt` 再套子元素**：`data-ppt="rect"` 只能是空 `<div>`（文字、编号都是它的并列兄弟元素）。
3. **图片节点必须就是 `<img>` 本身**，不能用 `<div data-ppt="image">` 包 `<img>`。
4. **几何与排版信息必须内联**：`width/height/left/top/font-size/line-height/color/font-weight/text-align` 写在元素自己的 `style` 里，不靠 class。
5. **每个 `data-ppt="text"` 必须有显式 `width` 与 `height`**，且高度要容纳文字，否则报「文字溢出」。
6. **不用 `<br>` 之外的行内标签**；需要不同字体/颜色就拆成并列 `text` 元素（例如数字用 Arial、中文用 YaHei 时拆两个元素）。
7. **不一次性写整篇 HTML**：先 `overwrite` 写头部与前 2–3 页，再 `append` 每次 2–3 页，最后以 `</body></html>` 收尾。

### 正确写法示例

```html
<!-- 页面标题区：英文小标 + 40px 墨色标题 + 副标，全篇统一 -->
<div data-ppt="text" style="position:absolute;left:88px;top:64px;width:420px;height:20px;font-size:12px;line-height:20px;font-family:Arial;font-weight:700;color:#3F7CB8;text-align:left;">CONTENTS</div>
<div data-ppt="text" style="position:absolute;left:88px;top:92px;width:1010px;height:52px;font-size:40px;line-height:52px;font-family:Microsoft YaHei;font-weight:700;color:#1F2A37;text-align:left;">四个部分，一条主线</div>
<div data-ppt="text" style="position:absolute;left:88px;top:150px;width:940px;height:26px;font-size:15px;line-height:26px;font-family:Microsoft YaHei;font-weight:400;color:#6F7F92;text-align:left;">从问题到落地：为什么做、怎么做、做完看什么</div>

<!-- 白色圆角卡 + 轻阴影 + 彩色图标块 + 卡标题 + 说明，全部并列 -->
<div data-ppt="rect" style="position:absolute;left:88px;top:200px;width:540px;height:180px;border-radius:20px;background:#FFFFFF;box-shadow:0 12px 32px rgba(23,23,64,0.10);"></div>
<div data-ppt="rect" style="position:absolute;left:116px;top:234px;width:64px;height:64px;border-radius:18px;background:#3F7CB8;"></div>
<div data-ppt="text" style="position:absolute;left:116px;top:234px;width:64px;height:64px;font-size:20px;line-height:64px;font-family:Arial;font-weight:700;color:#FFFFFF;text-align:center;">01</div>
<div data-ppt="text" style="position:absolute;left:200px;top:234px;width:390px;height:32px;font-size:22px;line-height:32px;font-family:Microsoft YaHei;font-weight:700;color:#1F2A37;text-align:left;">问题与成本</div>
<div data-ppt="text" style="position:absolute;left:200px;top:276px;width:390px;height:48px;font-size:14px;line-height:24px;font-family:Microsoft YaHei;font-weight:400;color:#6F7F92;text-align:left;">三类重复劳动，一年吃掉多少人力</div>

<!-- 封面：极浅蓝渐变 + 半透明光斑 + 胶囊眉标 -->
<!-- <section class="slide" style="background:linear-gradient(135deg,#FFFFFF 0%,#E9F2FB 100%);"> -->
```

### 文本

必须内联 `width`、`height`、`font-size`、`line-height`、`color`、`font-weight`、`text-align`。中文每行 16–34 字；字号只取以下几档：封面主标 64、章节标题 56、结语 46、页面标题 40、卡片标题 22/20、小节标题 17、正文 15/14、表格正文 13、pill 11–12、页脚 12。只允许纯文本与 `<br>`。

### 矩形、直线与遮罩

支持实色、`linear-gradient`（2 色标）、`border-radius`、`border`、`box-shadow`（单层外阴影）、`rgba` 半透明。不支持内阴影、多层阴影、图片背景、径向渐变。遮罩写法：一个 `rect` 铺在图片上方，`background:rgba(31,42,55,0.55)`，文字是另一个并列 `text` 元素。

### 图片

默认整篇无图；用户提供配图时放到 `decks/<slug>/images/` 并用相对路径引用。src 只允许工作区相对路径、`file:` URI、PNG/JPEG `data:image/...;base64,...`；**禁止**远程链接、SVG data URI、CSS 背景图、div 冒充图片，**禁止使用技能内置或工作区图库素材**。图片必须加载成功（`naturalWidth/naturalHeight > 0`），导出按容器比例居中裁切。

### 表格

使用标准 `table/thead/tbody/tr/th/td`，每行单元格数一致。构建时会切换为 PowerPoint「无样式、无网格」，**靠单元格填充与字重**表达：表头淡蓝底 `#E9F2FB` + `#3F7CB8` 字 13px 700；正文隔行 `#FFFFFF` / `#F5F7FA`；首列 14px 700 墨色 `#1F2A37`；不加竖线。关键数值列可用蓝 `#3F7CB8`。

### 图表

`data-chart` 必须是合法 JSON：

```json
{
  "type": "column",
  "colors": ["#3F7CB8", "#8FB6D8"],
  "categories": ["Q1", "Q2", "Q3", "Q4"],
  "series": [
    {"name": "按期完成", "values": [68, 79, 95, 97]},
    {"name": "目标线", "values": [75, 85, 90, 95]}
  ]
}
```

- `type`：`column`、`bar`、`line`、`area`、`pie`、`doughnut`。
- 每个系列数值数量必须等于分类数量，允许负数；饼图/环形图只允许一组系列。
- 容器内可放纯 CSS 图形做浏览器预览，真实数据以 `data-chart` 为准。
- 不使用 ECharts 等依赖页面 JavaScript 的图表库。

## 3. 视觉基线（浅蓝 + 浅灰简约）

- 画布 1280×720；左右边距 88px，上下 64px；内容宽 1104px；留白优先于填充。
- 底色：纸白 `#FFFFFF`、雾灰 `#F5F7FA`、淡蓝 `#E9F2FB` **交替**；封面与结语都用极浅蓝渐变（`#FFFFFF → #E9F2FB`），不用深色满版底。
- 配色（一套，不新增色系）：墨 `#1F2A37`、正文 `#44546A`、次要 `#6F7F92`/`#A3B0C0`、细线 `#E3E9F1`/`#D3DEEA`、主色蓝 `#3F7CB8`、浅蓝底 `#E9F2FB`、强调深蓝 `#2B5C8A`。
- 层级：页面标题 36–40、结论句 22–24、正文 16–18、注释 13–14、页脚 12；封面主标 64，KPI 56–72，装饰大数字 120–160。
- 封面：Georgia 大写眉标（13px `#3F7CB8`）→ 64px 墨色两行标题 → 56×2 深蓝短线（`#2B5C8A`）→ 20px 副标 → 一行说明 → 右下角装饰数字（Georgia 160px `#E6EEF7`）。
- 分隔：只用 1px 细线（`#E3E9F1`）或 2px 深蓝短线；**不画装饰色块、不用圆角卡片、不用阴影**。
- 表格：无竖线；表头 13px `#6F7F92`，行高 60–66，首列 16px `#1F2A37` 粗体，隔行 `#F5F7FA`，数字列右对齐可选。
- 图表：只放单/双系列，坐标轴与网格线用 `#E3E9F1`，图例 `#6F7F92`；右侧配 `READING` 结论 3 行。
- 字体：中文 `Microsoft YaHei`，数字与英文标签 `Georgia`。
- 禁止：标题装饰色条、彩色竖条、圆角卡片墙、阴影、emoji、图标墙、内置图库、远程图片、SVG 图标、满版截图。

## 4. 版式与节奏

| 版式 | 必须包含 |
|---|---|
| 封面 | Georgia 眉标 + 64px 两行标题 + 深蓝短线 + 20px 副标 + 一行说明 + 角落装饰大数字 |
| 结论开场 | 眉标 + 36px 结论标题 + 深蓝短线 + 3 条「Georgia 编号 + 18px 小标题 + 16px 说明」+ 右侧判断依据 |
| 指标条 | 眉标 + 36px 结论标题 + 3–4 组「Georgia 56–72px 数字 + 标签」，组间 1px 竖线 + 底部结论与来源 |
| 表格 | 眉标 + 36px 结论标题 + 4–5 行无竖线表格 + 底部一句解释 |
| 图表 | 眉标 + 结论标题 + 单/双系列图表 + 右侧 `READING` 三行结论 + 口径注 |
| 双栏对照 | 左 `BEFORE`、右 `AFTER`，中间 1px 竖线；两侧各 3 条要点 + 结果小字 |
| 时间线 | 一条 1px 横线 + 4 个节点（Georgia 28px 编号 + 18px 标题 + 14px 说明）+ 底部判断 |
| 结语 | 浅蓝渐变底 + 48px 两行判断 + 深蓝短线 + 3 条编号行动项 + 落款 |

- 全篇至少 3 种结构版式；白与雾灰必须交替，禁止连续 3 页同底色。
- 每页一个 ≥26px 焦点，标题与正文至少 2 倍字号差；全篇平均覆盖率 30%–70%。
- 要点写具体现象与数字；禁止空话、注水补页与"标题 + 三张卡片"的同构页面。

## 5. 配图（用户提供优先）

- 优先"排版与图形化"：细线、编号、表格与图表承担视觉，默认零配图。
- 用户提供图片时放到 `decks/<slug>/images/`，相对路径引用。**禁止内置图库与工作区素材**。
- 单页图片面积不超过 40%，不做满版背景大图；图上压字必须用 `rgba(31,42,55,0.55)` 遮罩。

## 6. 转换命令

先调用 Java 工具 `HtmlDeckRenderTool`：

```json
{"filePath":"decks/report.html","outputDir":"decks/report_html"}
```

返回 `{"ok":true,"manifest":"...","previewDir":"...","slides":7}`。再执行：

```json
{"skillName":"deck-studio","scriptPath":"scripts/build_html_deck.py","args":["--manifest","<manifest 绝对路径>","--out","<工作区绝对路径>/report.pptx"],"timeoutSeconds":180}
```

最后 `scripts/preview.py` 导出 PPTX PNG，与 `report_html/slide-*.png` 逐页对照。

## 7. 验收门禁

`visualQuality` 任一条件不满足即拒绝构建：缺少 ≥26px 焦点、单页只有单一字号、单页覆盖率 >90% 或全篇平均 >80%、单页元素 >30 个、颜色 <4、字号 <4 档、布局 <3 种、连续 3 页同底色、无图表/表格证据页、无渐变或色块页。

## 8. 失败原则

- 不把整页截图当作可编辑 PPTX 交付。
- 不静默忽略未标注元素、溢出、越界或远程资源。
- 修 HTML 后重跑渲染与构建，最多 3 次。
- 用户明确要求模板模式或 HTML 链路无法达标时，才用旧 `deck.json → build_deck.py` 兜底，并说明版式来源不同。
