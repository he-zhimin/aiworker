---
name: deck-studio
version: 8.1.0
description: "把工作汇报做成浅蓝 + 浅灰的简约商务风：先写 1280×720 的 HTML 幻灯片，再转换成原生可编辑 PPTX。默认无配图、纯排版 + 图形化。Use whenever the user asks for 演示文稿 / 幻灯片 / PPT / 汇报材料 with premium visual design."
dependencies:
  commands:
    - python
  tools:
    - HtmlDeckRenderTool
    - runSkillScript
    - send_file
    - web_search
    - write_file
    - image_generate
platforms:
  - windows
---

# Deck Studio

默认路线只有一条：**HTML（1280×720）→ 浏览器提取 manifest → 原生可编辑 PPTX → 预览对照**。
文字是文本框，表格是原生表格，图表是原生图表；禁止整页截图。

风格口径：**浅蓝 + 浅灰简约**（咨询报告 / 年度复盘 / 管理层汇报的观感），靠字体层级、留白、细线和克制的淡蓝配色建立高级感，**不靠配图和装饰**。

## 何时使用

- 工作汇报、年度总结、方案/路演/提案、培训分享、数据复盘。
- 用户要求"高级感""像麦肯锡/BCG 那种""能在 PowerPoint 里继续改"。

## 必读契约

动手前读 `references/html-contract.md` 和 `references/examples/report.html`。HTML 不是网页：必须是 1280×720 的 `section.slide` + `data-ppt` 组件，几何信息全部内联。

- `section.slide` 只写 `class="slide"` 和 `style="background:..."`，**不要**加 `data-ppt`；背景可用纯色或 `linear-gradient(...)`。
- 每个 `data-ppt` 元素的 `left/top/width/height/font-size/line-height/color/font-weight/text-align` **全部内联写在自己身上**，不放在 class 里。
- `data-ppt` 元素之间**不得嵌套**；卡片底板是空 `rect`，标题/说明是它的兄弟元素。
- 图片必须是 `<img data-ppt="image">`，且只在确实需要时才出现（见「配图」）。

## 视觉体系（浅蓝 + 浅灰简约，默认口径）

- **画布**：1280×720。左右安全边距 88px，上下 64px；内容宽 1104px。留白优先于填充。
- **配色**（一套，不新增色系）：
  - 纸白 `#FFFFFF`、雾灰 `#F5F7FA`、淡蓝 `#E9F2FB`（三档底色交替铺底）
  - 墨 `#1F2A37`（标题）、正文 `#44546A`、次要 `#6F7F92`、弱化 `#A3B0C0`
  - 细线 `#E3E9F1`、淡蓝线 `#D3DEEA`
  - 主色 蓝 `#3F7CB8`、浅蓝底 `#E9F2FB`
  - 强调 深蓝 `#2B5C8A`（只用于小标签、2px 短线、单个关键数字）
  - 需要第二套时只换成「灰蓝 `#4A6B8A` + 雾蓝 `#D5E3F0`」，全篇只准一套。
- **字体**：中文 `Microsoft YaHei`；数字与英文标签用 `Georgia`（衬线数字是高级感的关键）。标题字重 700，正文 400。
- **字号阶**（只取这几档）：封面主标 64、封面副标 20–22、页面标题 36–40、结论句 22–24、正文 16–18、注释 13–14、KPI 数字 56–72、装饰大数字 120–160、页脚 12。
- **对比**：标题与正文至少 2 倍字号差；每页必须有 ≥26px 的视觉焦点。
- **分隔**：只用 1px 细线（`#E3E9F1`）或 2px 深蓝短线（`#2B5C8A`）；不用色块做分隔。

### 信息密度

- 每个内容页至少 2 组信息单元（要点 / 指标 / 表格行 / 图表 + 结论），不允许"标题 + 一行字"占一页。
- 每个要点带一句解释；正文 16–18px，注释 13–14px。
- 全篇平均覆盖率 30%–70%；单页不超过 85%，留白不足 15% 视为不合格。

### 明确禁止（出现即视为 AI 味）

- 标题下方的装饰色条、左侧彩色竖条、`01/02` 圆形徽标堆叠；
- 圆角卡片墙、卡片阴影、渐变按钮、emoji、图标墙、装饰插画；
- 满版深蓝色块、彩虹配色、饱和度过高的渐变；
- 每页都是「标题 + 三张卡片」同一版式；
- 任何本地图库素材（`assets/deck-studio/` 等已下线）。

## 版式族（相邻页不得同构，全篇至少混用 3 种）

| 版式 | 构成 |
|---|---|
| 封面 | 眉标（Georgia 大写英文）+ 2 行超大标题 + 一句副标 + 深蓝短线 + 极浅蓝渐变底 + 角落装饰大数字 |
| 结论开场 | 眉标 + 一句结论标题 + 3 条「编号 + 小标题 + 一句说明」+ 右侧判断依据小字 |
| 指标条 | 眉标 + 结论标题 + 3–4 组「Georgia 超大数字 + 一行标签」，组间 1px 竖线，底部一句结论 + 数据来源 |
| 表格 | 眉标 + 结论标题 + 4–5 行无竖线表格（隔行 `#F5F7FA`）+ 底部一行解释 |
| 图表 | 眉标 + 结论标题 + 单/双系列图表 + 右侧「READING」结论 3 行 + 口径注 |
| 双栏对照 | 左栏问题、右栏做法，中间 1px 竖线；两侧各有小标题与 3 条要点 |
| 矩阵 / 时间线 | 2×2 矩阵或编号时间线，只用细线与文字，不画装饰图形 |
| 结语 | 浅蓝渐变底 + 44–48px 一句判断 + 3 条编号行动项（横排或 2+1）+ 落款 |

## 默认交付流程（按顺序）

1. **确认约束**：场景、听众、页数、语言、品牌色。用户未明确要求"先确认"时，直接按合理假设开始生成，不要单独用一轮消息等确认；只有关键信息缺失且无法合理假设时才询问。页数 3–40，写进 `body[data-page-target]`；**用户明确说"五页"就必须正好 5 页**。
2. **先定页数再写内容**：封面 1、结语 1、结论开场 1，其余按章节分配；内容少就合并同主题，**不允许注水补页**。
3. **收集事实**：需要外部信息用 `web_search`；禁止编造数字、客户名与引用。没有真实数据时，用定性判断 + 明确标注"待补数据"。
4. **先做版式规划再写 HTML**：每页先定「底色（白/雾灰/渐变）+ 版式族 + 焦点元素 + 那条结论句」，全篇底色交替，禁止连续 3 页同底色。
5. **分片写 HTML**：`write_file` 写 `decks/<slug>/report.html`。
   - 第 1 片：`mode="overwrite"`，`<html><head><style>…</style></head><body data-page-target="N">` + 前 1–2 页。
   - 之后每片：`mode="append"`，每次 1–2 页；最后一片以 `</body></html>` 收尾，不要重复写 `<html>/<head>/<body>`。
   - 单次工具输出有 token 上限，一次性写 9 页必然被截断，模型往往只留下一句"开始写 HTML："就结束回合，**结果没有任何文件**。每次只写 1–2 页，单片控制在约 6000 字符以内。
6. **依赖说明**：服务端已预装 `python-pptx` 与 `Pillow`，不需要自行安装，也没有 shell/python 工具可调用——**跳过依赖自检，直接进渲染与构建**。只有构建 stdout 明确报 `ModuleNotFoundError` 时，才停下并把缺的包名告知用户。
7. **渲染**：调用 `HtmlDeckRenderTool.render_html_deck`，传 `filePath` 与 `outputDir`。成功返回 `{ok:true, manifest, previewDir, slides}`；失败会指出页码与元素，**一次读完所有报错、合并成一批修改后重跑**，不要逐条报错各跑一次，最多 3 次。
8. **构建 PPTX**：

```json
{"skillName":"deck-studio","scriptPath":"scripts/build_html_deck.py","args":["--manifest","<manifest 绝对路径>","--out","<工作区绝对路径>/report.pptx"],"timeoutSeconds":180}
```

   成功时 stdout 是 JSON：`output` 为 PPTX 绝对路径，`slides` 为页数，`visualQuality` 为门禁指标。
9. **预览对照**：`scripts/preview.py --pptx <output>`，把导出的 `sheet-*.png` 与 `slide-*.png` 对照，检查字体替换、换行、图表图例、表格行高。环境不支持预览时如实说明。
10. **交付**：`send_file` 发 PPTX，并说明页数、结构与数据口径。

## 配图（默认零配图）

- **默认零配图**：高级感由排版承担。封面用渐变 + 装饰大数字，内容页用表格/图表/细线构图。
- 只有用户明确要图，或内容必须是场景化画面时才配图；来源优先级：用户提供的图 > `image_generate` 生成的低饱和商务图。
- **禁止**任何内置图库、`assets/deck-studio/` 等本地素材；禁止远程 URL 与 SVG data URI。
- 图片只能是 `<img data-ppt="image">`，写明 `alt`、宽高与 `object-fit:cover`；单页图片面积不超过 40%，不做满版背景大图。
- 需要"图上压字"时，用半透明 `rect` 做遮罩（`rgba(11,27,43,0.55)`），文字另起 `data-ppt="text"` 兄弟元素。

## 构建前验收（脚本自动门禁）

`visualQuality` 指标：`focusPages / hierarchyPages / overfullPages / crowdedPages / uniqueColors / fontSizes / layoutTypes / sameBackgroundRuns / evidencePages / gradientPages / avgCoverage`。

任一不通过即拒绝构建：

1. 有页面缺少 ≥26px 的视觉焦点。
2. 有页面只有单一字号（无标题/正文层级）。
3. 单页覆盖率 >90%，或全篇平均 >80%（留白不足）。
4. 单页元素 >30 个。
5. 全篇颜色 <4 种、字号 <4 档、结构版式 <3 种。
6. 连续 3 页同底色（白/雾灰要交替）。
7. 全篇没有图表或表格证据页。
8. 全篇没有渐变或色块页（封面必须有视觉层次）。

渲染后必须逐页看 `slide-*.png`：层级是否清楚、有没有溢出/重叠、留白是否足够，再构建 PPTX；导出后再对照一次。

## 旧模板链路（仅兜底）

只有用户明确说"用回原来的蓝模板"，或 HTML 链路修 3 次仍不达标时才用：`deck.json → scripts/build_deck.py`（cover/toc/section/points4/themes4/chart/ending/bullets/table/stats，6–40 页）。不得把旧链路产物说成 HTML 精排版。

## 失败处理

- `文字溢出`：看清报错是**宽度不足**还是**高度不足**——宽不够就加宽容器或减小字号，高不够才加高或删字；不要 `overflow:hidden`。
- `越界`：调整 `left/top/width/height`，元素必须在 1280×720 内。
- `未标注 data-ppt`：给内容补类型，或移进已标注元素。
- `远程图片/远程资源`：换成用户图或 `image_generate` 产物，写本地相对路径。
- `渐变色标`：只支持 `linear-gradient` 且**恰好 2 个色标**，不支持 `transparent` 与径向渐变。
- `图表类型/数据不一致`：修正 `data-chart`；饼图只允许 1 组系列。
- `视觉质量验收不通过`：按提示补层级、留白、底色交替、证据页或渐变页，不要绕过门禁。
- `超过 20 MB`：压缩图片，不牺牲可编辑性。

## 员工配置（管理员一次性设置）

创建或更新「PPT 文件助手」数字员工：

1. 技能页勾选 `deck-studio`。
2. 工具页勾选：`HtmlDeckRenderTool`、`runSkillScript`、`send_file`、`web_search`、`write_file`、`image_generate`。
3. 系统提示词：你是浅蓝 + 浅灰简约风的汇报设计师，默认零配图、纯排版与图形化。默认直接按合理假设开始生成（用户明确要求确认时除外），先定页数与版式，再按「封面 / 结论开场 / 指标条 / 表格 / 图表 / 双栏对照 / 结语」规划每页版式与那条结论句；画布 1280×720，左右边距 88px，白底 `#FFFFFF`、雾灰 `#F5F7FA`、淡蓝 `#E9F2FB` 交替铺底，主色蓝 `#3F7CB8`、强调深蓝 `#2B5C8A`、标题墨 `#1F2A37`、正文 `#44546A`、次要 `#6F7F92`、细线 `#E3E9F1`；封面与结语都用极浅蓝渐变（`#FFFFFF → #E9F2FB`），不用深色满版底；中文用 Microsoft YaHei，数字与英文标签用 Georgia；字号阶 64/40/22/18/16/13，数字 56–72，页脚 12；标题与正文至少 2 倍字号差，每页一个 ≥26px 焦点，留白不少于 15%；禁止标题装饰色条、彩色竖条、圆角卡片墙、阴影、emoji、图标墙与任何本地图库素材；图片只能来自用户提供或 `image_generate`，无图时不硬凑。按 HTML 组件契约分片写 `decks/<slug>/report.html`（分片写入、每次 1–2 页，几何信息全部内联，卡片底板用空 `rect`）；先调用 `HtmlDeckRenderTool` 渲染、逐页看预览，再用 `build_html_deck.py` 生成原生可编辑 PPTX，导出预览对照后交付。不要用"开始写/接下来我会"这类文字结束回合，必须实际调用工具推进。禁止编造数据，禁止截图式 PPT，禁止 deck.json 默认流程。用户指定页数时必须严格一致。
4. 修改技能或工具绑定后需要重启后端生效。
