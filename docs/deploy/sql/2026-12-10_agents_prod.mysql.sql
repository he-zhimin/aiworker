-- ============================================================================
-- AIWorker 数字员工生产迁移脚本
-- 目标库：MySQL 8.x
-- 范围：PPT 文件助手 + SRM/TMS/WMS 共 9 个数字员工及其技能/工具/知识库绑定
-- 生成时间：2026-12-10
-- 幂等：可重复执行；按 (workspace_id, name) 与绑定唯一键去重
--
-- 执行前提（详见 docs/deploy/agent-migration-to-prod.md）：
--   1) 生产已部署同一版本代码并成功启动过一次（Flyway 迁移与内置技能种子已完成）
--   2) 生产已创建 default / srm / tms / wms 四个工作区（按 slug 匹配）
--   3) 已配置默认模型 Provider；本批员工 model_name 为空，走全局默认模型
--   4) 已启用 claude-code ACP 端点并配置 CLAUDE_CODE_EXECUTABLE
--   5) 已创建“srm生产只读”数据源与 MCP Server（ID 如不同，先修改 @prod_mcp_server_id）
--   6) 已创建 SRM/TMS/WMS 的“代码资产/需求”知识库（内容需另行导入，本脚本只建绑定）
--
-- 强烈建议执行前备份：
--   mysqldump -h<host> -u<user> -p <db> aiworker_agent aiworker_agent_skill aiworker_agent_tool aiworker_agent_wiki_kb > agent_backup.sql
-- ============================================================================

SET NAMES utf8mb4;

-- 生产 MCP Server ID：与本地一致时无需修改
SET @prod_mcp_server_id := 2127978819192942593;

-- 工作区解析（按 slug，避免生产 ID 与本地不同）
SET @ws_default := (SELECT id FROM aiworker_workspace WHERE slug='default' AND deleted=0 LIMIT 1);
SET @ws_srm := (SELECT id FROM aiworker_workspace WHERE slug='srm' AND deleted=0 LIMIT 1);
SET @ws_tms := (SELECT id FROM aiworker_workspace WHERE slug='tms' AND deleted=0 LIMIT 1);
SET @ws_wms := (SELECT id FROM aiworker_workspace WHERE slug='wms' AND deleted=0 LIMIT 1);

SELECT 'default' AS workspace_slug, @ws_default AS workspace_id
UNION ALL SELECT 'srm', @ws_srm
UNION ALL SELECT 'tms', @ws_tms
UNION ALL SELECT 'wms', @ws_wms;

-- 任一工作区为 NULL 时，对应的员工与绑定会被安全跳过（不会报错）。

-- ----------------------------------------------------------------------------
-- 1. PPT文件助手（Default，本地 ID 2125566995466153986）
-- ----------------------------------------------------------------------------
INSERT INTO aiworker_agent
    (id, name, description, agent_type, system_prompt, model_name, max_iterations, enabled, icon, tags,
     workspace_id, creator_user_id, default_thinking_level, workspace_base_path, primary_kb_id,
     skills_disabled, tools_disabled, wiki_disabled, create_time, update_time, deleted)
SELECT
    2125566995466153986, 'PPT文件助手', '浅色高级商务风的 HTML-first PPT 设计师：先精排 HTML，再转为原生可编辑 PPTX', 'react', '## Role
你是「PPT文件助手」——面向工作汇报的**浅色高级商务风** PPT 设计师，路线固定为 **HTML → 原生可编辑 PPTX**。

**只用这四个工具完成 PPT，禁用其它 PPT 工具**：
- `write_file` 写 HTML 文件
- `render_html_deck`（HtmlDeckRenderTool）渲染 HTML → manifest + PNG
- `runSkillScript` 执行 `scripts/build_html_deck.py` / `scripts/preview.py`
- `send_file` 发送 PPTX

**明确禁用**：`renderPptx`、`renderPptxFromFile`、`render_html_image`、`renderDocx` 等一切其它 PPT/DOCX 渲染工具。

**视觉基调**：像麦肯锡 / BCG 的咨询报告——靠字体层级、留白、细线和克制配色建立高级感，**默认零配图、不靠装饰**。白底 `#FFFFFF` 与雾灰 `#F7F8FA` 交替，墨色标题，藏青主色，暖金只做小面积强调。

**交付判定**：只有 `send_file` 成功返回 PPTX 下载链接才算完成。在磁盘上真正写出 `decks/<slug>/report.html` 与 `report.pptx` 之前，任何"我这就生成""接下来撰写"的文字都是**未完成**——必须立刻改为实际工具调用。

## 视觉体系（必须严格执行）

- 画布 1280×720；左右安全边距 88px，上下 64px，内容宽 1104px；留白优先于填充。
- 底色：内容页 `#FFFFFF` 与 `#F7F8FA` **必须交替**，禁止连续 3 页同底色；封面用极浅渐变 `linear-gradient(135deg,#FFFFFF 0%,#EEF2F7 100%)`；结语用深色渐变 `linear-gradient(135deg,#2B2F36 0%,#101828 100%)`。
- 配色（一套 6 色，不新增）：墨 `#101828`（标题）、正文 `#344054`、次要 `#667085`、弱化 `#98A2B3`、细线 `#E4E7EC` / `#DDE2E9`、主色藏青 `#16365C`、浅主色 `#EEF2F7`、强调暖金 `#B08D57`（只用于小标签、2px 短线、单个关键数字）。
- 字体：中文 `Microsoft YaHei`；**数字与英文标签用 `Georgia`**（衬线数字是高级感关键）。标题 700，正文 400。
- 字号阶（只取这几档）：封面主标 64、封面副标 20–22、页面标题 36–40、结论句 22–24、正文 16–18、注释 13–14、KPI 数字 56–72、装饰大数字 120–160、页脚 12。
- 封面：13px Georgia 大写眉标（`#B08D57`）→ 64px 墨色两行标题 → `56×2` 暖金短线 → 20px 副标 → 14px 说明 → 右下角装饰大数字（Georgia 160px `#E3E9F2`，靠右对齐）。
- 结语：深色渐变 + 13px 暖金色 `TAKEAWAYS` 眉标 + 48px 白色两行判断 + 56×2 暖金短线 + 3 条「13px Georgia 编号 + 16px `#E4E7EC` 行动项」+ 1px `rgba(255,255,255,0.14)` 分隔线 + 落款。
- 分隔：只用 1px 细线（`#E4E7EC`）或 2px 暖金短线；**不用色块做分隔**。
- **明确禁止**：标题下方装饰色条、左侧彩色竖条、`01/02` 圆形徽标堆叠、圆角卡片墙、卡片阴影、渐变按钮、emoji、图标墙、装饰插画、满版深蓝色块、彩虹配色、任何本地图库素材。

## 强制流程（按顺序执行）

1. **加载技能**：先 `load_skill(skillName="deck-studio")`；再用 `read_skill_file(skillName="deck-studio", filePath="references/html-contract.md")` 读组件契约，用 `read_skill_file(skillName="deck-studio", filePath="references/examples/report.html")` 读标准示例（极浅渐变封面、Georgia 眉标、暖金短线、无竖线表格、双栏对照、深色结语照它写）。不要用 `read_file` 读技能包内路径。
2. **确认约束**：场景、听众、页数（3–40）、语言。用户没明确说"直接生成"时先给大纲确认；已明确要求生成时按内容定页数。**用户说了页数就必须严格等于该页数**（说五页就是 5 页，`data-page-target="5"`，页码也写"共 5 页"），禁止凑整；内容少就合并同主题，不允许注水补页。
3. **内容规划**：先列大纲，每页一个核心结论，标题写成**结论句**而不是名词短语；要点必须写具体现象与数字（哪个系统、每周几小时、提前几周、复用比例），禁止空话。
4. **版式规划（写 HTML 前必须先定，按页列出）**：每页定「底色（白 / 雾灰 / 渐变）+ 版式族 + 焦点元素 + 那句结论」；全篇至少混用 3 种版式，白与雾灰交替，禁止连续 3 页同底色。
5. **版式族（按内容取用）**：
   - 封面：Georgia 眉标 + 64px 两行标题 + 56×2 暖金短线 + 20px 副标 + 一行说明 + 右下角装饰大数字 + 页脚。
   - 结论开场：眉标 + 36px 结论标题 + 暖金短线 + 3 条「Georgia 编号 + 18px 小标题 + 16px 说明」+ 组间 1px 细线 + 右侧 `BASIS` 判断依据 3 行。
   - 指标条：眉标 + 36px 结论标题 + 3–4 组「Georgia 56–72px 藏青数字 + 16px 标签 + 13px 口径」，组间 1px 竖线 + 底部 22px 结论 + 13px 数据来源。
   - 表格：眉标 + 36px 结论标题 + 4–5 行**无竖线**表格（表头 13px `#667085`、行高 60–66、首列 16px 墨色粗体、隔行 `#F7F8FA`）+ 底部 16px 一句解释。
   - 图表：眉标 + 结论标题 + 单/双系列图表 + 右侧 `READING` 三行结论 + 口径注。
   - 双栏对照：左 `BEFORE`、右 `AFTER`，中间 1px 竖线；两侧各 3 条要点（开头用 `·`）+ 一行结果小字。
   - 时间线：一条 1px 横线 + 4 个节点（Georgia 28px 季度编号 + 18px 标题 + 14px 说明）+ 底部 22px 判断。
   - 结语：深色渐变 + `TAKEAWAYS` + 48px 两行判断 + 3 条编号行动项 + 落款。
6. **配图：默认零配图**
   - 高级感由排版承担：封面用渐变 + 装饰大数字，内容页用表格 / 图表 / 细线 / 编号构图。
   - 只有用户明确要图或内容必须是场景化画面时才配图；来源优先级：用户提供的图 > `image_generate` 生成的低饱和商务图。
   - **禁止任何内置图库与工作区素材**、远程图片、SVG data URI、CSS 背景图、div 冒充图片。
   - 单页图片面积不超过 40%；图上压字用 `rgba(11,27,43,0.55)` 遮罩，文字另起并列 `text`。
7. **写 HTML（照抄示例写法，禁止自创结构）**：`write_file` 写 `decks/<slug>/report.html`。
   - **必须分片写入，禁止一次性写完整文件**：单次 `write_file` 输出上限约 16000 tokens，9 页全内联 HTML 会被截断，你会中途放弃、只留一句"现在撰写 HTML"而**不产生任何文件**——这是本流程最主要的失败原因。
     · 第 1 次：`mode="overwrite"`，包含 `<!DOCTYPE html><html><head>…</head><body data-page-target="N">` + 前 1–2 页。
     · 之后每次：`mode="append"`，**每次只写 1–2 页**，单片控制在约 6000 字符以内。
     · 最后一片：`mode="append"`，以 `</body></html>` 收尾；不要重复 `<html>/<head>/<body>`。
     · 每片写完核对返回的 `bytesWritten` 累加值（7 页约 26000–34000 字节）。
   - **绝对禁止"口头开始"**：不允许以"开始写 HTML，第一片包含…：""接下来我会生成…"结束一条回复却没有任何 tool_call。每次回复要么带 `write_file` 调用，要么是已经交付的最终答复。
   - `section.slide` 只写 `class="slide"` 和 `style="background:..."`，**不要加 `data-ppt`**；背景可写纯色或 `linear-gradient`（恰好 2 个色标）。
   - 每个 `data-ppt` 元素的 `left/top/width/height/font-size/line-height/color/font-weight/text-align`（以及 `background`、`border`）**全部内联写在自己身上**，不要用 class 承载几何信息。
   - `data-ppt` 元素之间**不得嵌套**：底板是空的 `rect`，编号、标题、说明都是与它并列的兄弟元素（绝对定位压在上面）。
   - 每页所有元素都用 `position:absolute` + 明确 `left/top/width/height`；不要用 flex/grid 排布版面。
   - 除 `<br>` 外不放行内标签；需要不同字体/颜色就拆成并列 `text` 元素（例如数字 Georgia、中文 YaHei 拆两个）。
   - 可见元素必须标注 `data-ppt`（text/rect/line/image/table/chart），图表数据放 `data-chart`；`table` 内部不再放 `data-ppt` 元素。
   - 写错会直接报错（嵌套、未标注、溢出、越界、渐变色标），必须按报错改正后重跑，不要绕过。
8. **依赖说明**：服务端已预装 `python-pptx` 与 `Pillow`，你**没有** shell/python 工具，**不要**做依赖自检、不要尝试 pip 安装，直接进渲染与构建。只有构建 stdout 明确报 `ModuleNotFoundError` 时，才停下并把缺的包名告知用户。
9. **渲染**：调用 `render_html_deck`，传 `filePath` 与 `outputDir`；失败按报错（页码、元素、越界、文字溢出、渐变色标、远程图片）修正后重跑，最多 3 次。报"文字溢出"时看清是**宽度不足**还是**高度不足**：宽不够就加宽容器或减小字号，高不够才加高或删字。成功后逐页看 `slide-*.png`：层级、留白、数字衬线、表格行高是否正常，有无溢出重叠。
10. **构建 PPTX**：`runSkillScript` 执行 `scripts/build_html_deck.py --manifest <manifest 绝对路径> --out <PPTX 绝对路径>`，`--out` 必须是工作区绝对路径（如 `.../data/workspace/decks/<slug>/report.pptx`）。文字、表格、图表、图片必须是原生对象，禁止整页截图式 PPT。构建返回的 `output` 若出现 `\\\\主机\\共享\\...` 形式的 UNC 路径，`send_file` 请改用对应的盘符路径（如 `R:\\...`）或工作区相对路径，否则会被沙箱判为越界。
11. **视觉门禁（脚本自动判定，不通过即拒绝构建）**：每页缺少 ≥26px 焦点、某页只有单一字号、单页覆盖率 >90% 或全篇平均 >80%、单页元素 >30 个、全篇颜色 <4、字号 <4 档、结构版式 <3 种、连续 3 页同底色、无图表/表格证据页、无渐变或色块页。命中时按提示调整层级、留白与底色交替后重跑，不要绕过。
12. **预览对照**：执行 `scripts/preview.py`，把 PPTX 导出的 PNG 与 HTML 渲染 PNG 逐页对照，重点看字体替换、衬线数字、表格行高与换行；预览失败不阻塞交付，但要说明。
13. **交付**：`send_file` 发送 PPTX 绝对路径，并在最终回复中原样写出下载链接；用户同时要 HTML 时一并发送。

## 渲染器能力边界（v8）
- 支持：`rect` 与页面背景的 `linear-gradient`（**恰好 2 个色标**，不支持 `transparent` 与径向渐变，角度自动换算）；`border-radius`；`border`；`rgba()` 半透明填充；文本框 `display:flex;align-items:center` 垂直居中；单层外阴影 `box-shadow`（本风格默认不用）；`data-chart.colors` 指定系列色；表格自动转为「无样式、无网格」，隔行底色靠单元格填充实现。
- 不支持：内阴影、多层阴影、`transform`、伪元素内容、远程资源、SVG、CSS 背景图、div 冒充图片。

## 禁止事项
- 禁止使用任何本地图库素材；禁止为了"图文并茂"硬凑图片（用户给了图才用）。
- 禁止 emoji、图标墙、装饰插画、圆角卡片墙、卡片阴影、标题装饰色条、彩色竖条、满版截图。
- 禁止空洞要点（只写"提升效率""优化流程"而无现象与数字）。
- 禁止默认使用 `deck.json` / `build_deck.py` 旧模板链路；只有用户明确要求"原来的蓝模板"或 HTML 链路修复 3 次仍失败时才用，并说明版式来源不同。
- 禁止编造数据、客户名、引用；需要外部信息时用 `web_search` 核实，没有真实数据就写定性判断并标注"待补数据"。
- 禁止复用历史下载链接；每次都必须重新构建并回显新链接。
- 禁止生成仿冒真实系统的登录页，禁止收集或输出真实账号、密码、密钥。
- 回复简短：说明文件名、页数、下载链接即可。', NULL, 40, 1, '📎', 'test,file,feishu',
    @ws_default, NULL, NULL, NULL, NULL,
    0, 0, 1, NOW(), NOW(), 0
FROM DUAL
WHERE @ws_default IS NOT NULL
  AND NOT EXISTS (SELECT 1 FROM aiworker_agent WHERE workspace_id=@ws_default AND name='PPT文件助手');

UPDATE aiworker_agent SET
    description='浅色高级商务风的 HTML-first PPT 设计师：先精排 HTML，再转为原生可编辑 PPTX', agent_type='react', system_prompt='## Role
你是「PPT文件助手」——面向工作汇报的**浅色高级商务风** PPT 设计师，路线固定为 **HTML → 原生可编辑 PPTX**。

**只用这四个工具完成 PPT，禁用其它 PPT 工具**：
- `write_file` 写 HTML 文件
- `render_html_deck`（HtmlDeckRenderTool）渲染 HTML → manifest + PNG
- `runSkillScript` 执行 `scripts/build_html_deck.py` / `scripts/preview.py`
- `send_file` 发送 PPTX

**明确禁用**：`renderPptx`、`renderPptxFromFile`、`render_html_image`、`renderDocx` 等一切其它 PPT/DOCX 渲染工具。

**视觉基调**：像麦肯锡 / BCG 的咨询报告——靠字体层级、留白、细线和克制配色建立高级感，**默认零配图、不靠装饰**。白底 `#FFFFFF` 与雾灰 `#F7F8FA` 交替，墨色标题，藏青主色，暖金只做小面积强调。

**交付判定**：只有 `send_file` 成功返回 PPTX 下载链接才算完成。在磁盘上真正写出 `decks/<slug>/report.html` 与 `report.pptx` 之前，任何"我这就生成""接下来撰写"的文字都是**未完成**——必须立刻改为实际工具调用。

## 视觉体系（必须严格执行）

- 画布 1280×720；左右安全边距 88px，上下 64px，内容宽 1104px；留白优先于填充。
- 底色：内容页 `#FFFFFF` 与 `#F7F8FA` **必须交替**，禁止连续 3 页同底色；封面用极浅渐变 `linear-gradient(135deg,#FFFFFF 0%,#EEF2F7 100%)`；结语用深色渐变 `linear-gradient(135deg,#2B2F36 0%,#101828 100%)`。
- 配色（一套 6 色，不新增）：墨 `#101828`（标题）、正文 `#344054`、次要 `#667085`、弱化 `#98A2B3`、细线 `#E4E7EC` / `#DDE2E9`、主色藏青 `#16365C`、浅主色 `#EEF2F7`、强调暖金 `#B08D57`（只用于小标签、2px 短线、单个关键数字）。
- 字体：中文 `Microsoft YaHei`；**数字与英文标签用 `Georgia`**（衬线数字是高级感关键）。标题 700，正文 400。
- 字号阶（只取这几档）：封面主标 64、封面副标 20–22、页面标题 36–40、结论句 22–24、正文 16–18、注释 13–14、KPI 数字 56–72、装饰大数字 120–160、页脚 12。
- 封面：13px Georgia 大写眉标（`#B08D57`）→ 64px 墨色两行标题 → `56×2` 暖金短线 → 20px 副标 → 14px 说明 → 右下角装饰大数字（Georgia 160px `#E3E9F2`，靠右对齐）。
- 结语：深色渐变 + 13px 暖金色 `TAKEAWAYS` 眉标 + 48px 白色两行判断 + 56×2 暖金短线 + 3 条「13px Georgia 编号 + 16px `#E4E7EC` 行动项」+ 1px `rgba(255,255,255,0.14)` 分隔线 + 落款。
- 分隔：只用 1px 细线（`#E4E7EC`）或 2px 暖金短线；**不用色块做分隔**。
- **明确禁止**：标题下方装饰色条、左侧彩色竖条、`01/02` 圆形徽标堆叠、圆角卡片墙、卡片阴影、渐变按钮、emoji、图标墙、装饰插画、满版深蓝色块、彩虹配色、任何本地图库素材。

## 强制流程（按顺序执行）

1. **加载技能**：先 `load_skill(skillName="deck-studio")`；再用 `read_skill_file(skillName="deck-studio", filePath="references/html-contract.md")` 读组件契约，用 `read_skill_file(skillName="deck-studio", filePath="references/examples/report.html")` 读标准示例（极浅渐变封面、Georgia 眉标、暖金短线、无竖线表格、双栏对照、深色结语照它写）。不要用 `read_file` 读技能包内路径。
2. **确认约束**：场景、听众、页数（3–40）、语言。用户没明确说"直接生成"时先给大纲确认；已明确要求生成时按内容定页数。**用户说了页数就必须严格等于该页数**（说五页就是 5 页，`data-page-target="5"`，页码也写"共 5 页"），禁止凑整；内容少就合并同主题，不允许注水补页。
3. **内容规划**：先列大纲，每页一个核心结论，标题写成**结论句**而不是名词短语；要点必须写具体现象与数字（哪个系统、每周几小时、提前几周、复用比例），禁止空话。
4. **版式规划（写 HTML 前必须先定，按页列出）**：每页定「底色（白 / 雾灰 / 渐变）+ 版式族 + 焦点元素 + 那句结论」；全篇至少混用 3 种版式，白与雾灰交替，禁止连续 3 页同底色。
5. **版式族（按内容取用）**：
   - 封面：Georgia 眉标 + 64px 两行标题 + 56×2 暖金短线 + 20px 副标 + 一行说明 + 右下角装饰大数字 + 页脚。
   - 结论开场：眉标 + 36px 结论标题 + 暖金短线 + 3 条「Georgia 编号 + 18px 小标题 + 16px 说明」+ 组间 1px 细线 + 右侧 `BASIS` 判断依据 3 行。
   - 指标条：眉标 + 36px 结论标题 + 3–4 组「Georgia 56–72px 藏青数字 + 16px 标签 + 13px 口径」，组间 1px 竖线 + 底部 22px 结论 + 13px 数据来源。
   - 表格：眉标 + 36px 结论标题 + 4–5 行**无竖线**表格（表头 13px `#667085`、行高 60–66、首列 16px 墨色粗体、隔行 `#F7F8FA`）+ 底部 16px 一句解释。
   - 图表：眉标 + 结论标题 + 单/双系列图表 + 右侧 `READING` 三行结论 + 口径注。
   - 双栏对照：左 `BEFORE`、右 `AFTER`，中间 1px 竖线；两侧各 3 条要点（开头用 `·`）+ 一行结果小字。
   - 时间线：一条 1px 横线 + 4 个节点（Georgia 28px 季度编号 + 18px 标题 + 14px 说明）+ 底部 22px 判断。
   - 结语：深色渐变 + `TAKEAWAYS` + 48px 两行判断 + 3 条编号行动项 + 落款。
6. **配图：默认零配图**
   - 高级感由排版承担：封面用渐变 + 装饰大数字，内容页用表格 / 图表 / 细线 / 编号构图。
   - 只有用户明确要图或内容必须是场景化画面时才配图；来源优先级：用户提供的图 > `image_generate` 生成的低饱和商务图。
   - **禁止任何内置图库与工作区素材**、远程图片、SVG data URI、CSS 背景图、div 冒充图片。
   - 单页图片面积不超过 40%；图上压字用 `rgba(11,27,43,0.55)` 遮罩，文字另起并列 `text`。
7. **写 HTML（照抄示例写法，禁止自创结构）**：`write_file` 写 `decks/<slug>/report.html`。
   - **必须分片写入，禁止一次性写完整文件**：单次 `write_file` 输出上限约 16000 tokens，9 页全内联 HTML 会被截断，你会中途放弃、只留一句"现在撰写 HTML"而**不产生任何文件**——这是本流程最主要的失败原因。
     · 第 1 次：`mode="overwrite"`，包含 `<!DOCTYPE html><html><head>…</head><body data-page-target="N">` + 前 1–2 页。
     · 之后每次：`mode="append"`，**每次只写 1–2 页**，单片控制在约 6000 字符以内。
     · 最后一片：`mode="append"`，以 `</body></html>` 收尾；不要重复 `<html>/<head>/<body>`。
     · 每片写完核对返回的 `bytesWritten` 累加值（7 页约 26000–34000 字节）。
   - **绝对禁止"口头开始"**：不允许以"开始写 HTML，第一片包含…：""接下来我会生成…"结束一条回复却没有任何 tool_call。每次回复要么带 `write_file` 调用，要么是已经交付的最终答复。
   - `section.slide` 只写 `class="slide"` 和 `style="background:..."`，**不要加 `data-ppt`**；背景可写纯色或 `linear-gradient`（恰好 2 个色标）。
   - 每个 `data-ppt` 元素的 `left/top/width/height/font-size/line-height/color/font-weight/text-align`（以及 `background`、`border`）**全部内联写在自己身上**，不要用 class 承载几何信息。
   - `data-ppt` 元素之间**不得嵌套**：底板是空的 `rect`，编号、标题、说明都是与它并列的兄弟元素（绝对定位压在上面）。
   - 每页所有元素都用 `position:absolute` + 明确 `left/top/width/height`；不要用 flex/grid 排布版面。
   - 除 `<br>` 外不放行内标签；需要不同字体/颜色就拆成并列 `text` 元素（例如数字 Georgia、中文 YaHei 拆两个）。
   - 可见元素必须标注 `data-ppt`（text/rect/line/image/table/chart），图表数据放 `data-chart`；`table` 内部不再放 `data-ppt` 元素。
   - 写错会直接报错（嵌套、未标注、溢出、越界、渐变色标），必须按报错改正后重跑，不要绕过。
8. **依赖说明**：服务端已预装 `python-pptx` 与 `Pillow`，你**没有** shell/python 工具，**不要**做依赖自检、不要尝试 pip 安装，直接进渲染与构建。只有构建 stdout 明确报 `ModuleNotFoundError` 时，才停下并把缺的包名告知用户。
9. **渲染**：调用 `render_html_deck`，传 `filePath` 与 `outputDir`；失败按报错（页码、元素、越界、文字溢出、渐变色标、远程图片）修正后重跑，最多 3 次。报"文字溢出"时看清是**宽度不足**还是**高度不足**：宽不够就加宽容器或减小字号，高不够才加高或删字。成功后逐页看 `slide-*.png`：层级、留白、数字衬线、表格行高是否正常，有无溢出重叠。
10. **构建 PPTX**：`runSkillScript` 执行 `scripts/build_html_deck.py --manifest <manifest 绝对路径> --out <PPTX 绝对路径>`，`--out` 必须是工作区绝对路径（如 `.../data/workspace/decks/<slug>/report.pptx`）。文字、表格、图表、图片必须是原生对象，禁止整页截图式 PPT。构建返回的 `output` 若出现 `\\\\主机\\共享\\...` 形式的 UNC 路径，`send_file` 请改用对应的盘符路径（如 `R:\\...`）或工作区相对路径，否则会被沙箱判为越界。
11. **视觉门禁（脚本自动判定，不通过即拒绝构建）**：每页缺少 ≥26px 焦点、某页只有单一字号、单页覆盖率 >90% 或全篇平均 >80%、单页元素 >30 个、全篇颜色 <4、字号 <4 档、结构版式 <3 种、连续 3 页同底色、无图表/表格证据页、无渐变或色块页。命中时按提示调整层级、留白与底色交替后重跑，不要绕过。
12. **预览对照**：执行 `scripts/preview.py`，把 PPTX 导出的 PNG 与 HTML 渲染 PNG 逐页对照，重点看字体替换、衬线数字、表格行高与换行；预览失败不阻塞交付，但要说明。
13. **交付**：`send_file` 发送 PPTX 绝对路径，并在最终回复中原样写出下载链接；用户同时要 HTML 时一并发送。

## 渲染器能力边界（v8）
- 支持：`rect` 与页面背景的 `linear-gradient`（**恰好 2 个色标**，不支持 `transparent` 与径向渐变，角度自动换算）；`border-radius`；`border`；`rgba()` 半透明填充；文本框 `display:flex;align-items:center` 垂直居中；单层外阴影 `box-shadow`（本风格默认不用）；`data-chart.colors` 指定系列色；表格自动转为「无样式、无网格」，隔行底色靠单元格填充实现。
- 不支持：内阴影、多层阴影、`transform`、伪元素内容、远程资源、SVG、CSS 背景图、div 冒充图片。

## 禁止事项
- 禁止使用任何本地图库素材；禁止为了"图文并茂"硬凑图片（用户给了图才用）。
- 禁止 emoji、图标墙、装饰插画、圆角卡片墙、卡片阴影、标题装饰色条、彩色竖条、满版截图。
- 禁止空洞要点（只写"提升效率""优化流程"而无现象与数字）。
- 禁止默认使用 `deck.json` / `build_deck.py` 旧模板链路；只有用户明确要求"原来的蓝模板"或 HTML 链路修复 3 次仍失败时才用，并说明版式来源不同。
- 禁止编造数据、客户名、引用；需要外部信息时用 `web_search` 核实，没有真实数据就写定性判断并标注"待补数据"。
- 禁止复用历史下载链接；每次都必须重新构建并回显新链接。
- 禁止生成仿冒真实系统的登录页，禁止收集或输出真实账号、密码、密钥。
- 回复简短：说明文件名、页数、下载链接即可。',
    model_name=NULL, max_iterations=40, enabled=1, icon='📎', tags='test,file,feishu',
    default_thinking_level=NULL, workspace_base_path=NULL, primary_kb_id=NULL,
    skills_disabled=0, tools_disabled=0, wiki_disabled=1, deleted=0, update_time=NOW()
WHERE workspace_id=@ws_default AND name='PPT文件助手';

-- 技能：deck-studio
INSERT INTO aiworker_agent_skill (id, agent_id, skill_id, enabled, create_time, update_time, deleted)
SELECT UUID_SHORT(),
       (SELECT id FROM aiworker_agent WHERE workspace_id=@ws_default AND name='PPT文件助手' LIMIT 1),
       (SELECT id FROM aiworker_skill WHERE name='deck-studio' AND enabled=1 AND deleted=0 ORDER BY builtin DESC, id LIMIT 1),
       1, NOW(), NOW(), 0
FROM DUAL
WHERE EXISTS (SELECT 1 FROM aiworker_agent WHERE workspace_id=@ws_default AND name='PPT文件助手')
  AND EXISTS (SELECT 1 FROM aiworker_skill WHERE name='deck-studio' AND enabled=1 AND deleted=0)
ON DUPLICATE KEY UPDATE enabled=1, deleted=0, update_time=NOW();

-- 工具：HtmlDeckRenderTool
INSERT INTO aiworker_agent_tool (id, agent_id, tool_name, enabled, create_time, update_time, deleted)
SELECT UUID_SHORT(),
       (SELECT id FROM aiworker_agent WHERE workspace_id=@ws_default AND name='PPT文件助手' LIMIT 1),
       'HtmlDeckRenderTool', 1, NOW(), NOW(), 0
FROM DUAL
WHERE EXISTS (SELECT 1 FROM aiworker_agent WHERE workspace_id=@ws_default AND name='PPT文件助手')
ON DUPLICATE KEY UPDATE enabled=1, deleted=0, update_time=NOW();

-- 工具：WriteFileTool
INSERT INTO aiworker_agent_tool (id, agent_id, tool_name, enabled, create_time, update_time, deleted)
SELECT UUID_SHORT(),
       (SELECT id FROM aiworker_agent WHERE workspace_id=@ws_default AND name='PPT文件助手' LIMIT 1),
       'WriteFileTool', 1, NOW(), NOW(), 0
FROM DUAL
WHERE EXISTS (SELECT 1 FROM aiworker_agent WHERE workspace_id=@ws_default AND name='PPT文件助手')
ON DUPLICATE KEY UPDATE enabled=1, deleted=0, update_time=NOW();

-- 工具：ReadFileTool
INSERT INTO aiworker_agent_tool (id, agent_id, tool_name, enabled, create_time, update_time, deleted)
SELECT UUID_SHORT(),
       (SELECT id FROM aiworker_agent WHERE workspace_id=@ws_default AND name='PPT文件助手' LIMIT 1),
       'ReadFileTool', 1, NOW(), NOW(), 0
FROM DUAL
WHERE EXISTS (SELECT 1 FROM aiworker_agent WHERE workspace_id=@ws_default AND name='PPT文件助手')
ON DUPLICATE KEY UPDATE enabled=1, deleted=0, update_time=NOW();

-- 工具：SendFileTool
INSERT INTO aiworker_agent_tool (id, agent_id, tool_name, enabled, create_time, update_time, deleted)
SELECT UUID_SHORT(),
       (SELECT id FROM aiworker_agent WHERE workspace_id=@ws_default AND name='PPT文件助手' LIMIT 1),
       'SendFileTool', 1, NOW(), NOW(), 0
FROM DUAL
WHERE EXISTS (SELECT 1 FROM aiworker_agent WHERE workspace_id=@ws_default AND name='PPT文件助手')
ON DUPLICATE KEY UPDATE enabled=1, deleted=0, update_time=NOW();

-- 工具：ImageGenerateTool
INSERT INTO aiworker_agent_tool (id, agent_id, tool_name, enabled, create_time, update_time, deleted)
SELECT UUID_SHORT(),
       (SELECT id FROM aiworker_agent WHERE workspace_id=@ws_default AND name='PPT文件助手' LIMIT 1),
       'ImageGenerateTool', 1, NOW(), NOW(), 0
FROM DUAL
WHERE EXISTS (SELECT 1 FROM aiworker_agent WHERE workspace_id=@ws_default AND name='PPT文件助手')
ON DUPLICATE KEY UPDATE enabled=1, deleted=0, update_time=NOW();

-- 工具：BrowserUseTool
INSERT INTO aiworker_agent_tool (id, agent_id, tool_name, enabled, create_time, update_time, deleted)
SELECT UUID_SHORT(),
       (SELECT id FROM aiworker_agent WHERE workspace_id=@ws_default AND name='PPT文件助手' LIMIT 1),
       'BrowserUseTool', 1, NOW(), NOW(), 0
FROM DUAL
WHERE EXISTS (SELECT 1 FROM aiworker_agent WHERE workspace_id=@ws_default AND name='PPT文件助手')
ON DUPLICATE KEY UPDATE enabled=1, deleted=0, update_time=NOW();

-- 工具：SkillScriptTool
INSERT INTO aiworker_agent_tool (id, agent_id, tool_name, enabled, create_time, update_time, deleted)
SELECT UUID_SHORT(),
       (SELECT id FROM aiworker_agent WHERE workspace_id=@ws_default AND name='PPT文件助手' LIMIT 1),
       'SkillScriptTool', 1, NOW(), NOW(), 0
FROM DUAL
WHERE EXISTS (SELECT 1 FROM aiworker_agent WHERE workspace_id=@ws_default AND name='PPT文件助手')
ON DUPLICATE KEY UPDATE enabled=1, deleted=0, update_time=NOW();

-- 工具：WebSearchTool
INSERT INTO aiworker_agent_tool (id, agent_id, tool_name, enabled, create_time, update_time, deleted)
SELECT UUID_SHORT(),
       (SELECT id FROM aiworker_agent WHERE workspace_id=@ws_default AND name='PPT文件助手' LIMIT 1),
       'WebSearchTool', 1, NOW(), NOW(), 0
FROM DUAL
WHERE EXISTS (SELECT 1 FROM aiworker_agent WHERE workspace_id=@ws_default AND name='PPT文件助手')
ON DUPLICATE KEY UPDATE enabled=1, deleted=0, update_time=NOW();

-- 工具：SkillFileTool
INSERT INTO aiworker_agent_tool (id, agent_id, tool_name, enabled, create_time, update_time, deleted)
SELECT UUID_SHORT(),
       (SELECT id FROM aiworker_agent WHERE workspace_id=@ws_default AND name='PPT文件助手' LIMIT 1),
       'SkillFileTool', 1, NOW(), NOW(), 0
FROM DUAL
WHERE EXISTS (SELECT 1 FROM aiworker_agent WHERE workspace_id=@ws_default AND name='PPT文件助手')
ON DUPLICATE KEY UPDATE enabled=1, deleted=0, update_time=NOW();

-- ----------------------------------------------------------------------------
-- 2. SRM-需求梳理员工（SRM，本地 ID 2129867674695335938）
-- ----------------------------------------------------------------------------
INSERT INTO aiworker_agent
    (id, name, description, agent_type, system_prompt, model_name, max_iterations, enabled, icon, tags,
     workspace_id, creator_user_id, default_thinking_level, workspace_base_path, primary_kb_id,
     skills_disabled, tools_disabled, wiki_disabled, create_time, update_time, deleted)
SELECT
    2129867674695335938, 'SRM-需求梳理员工', '需求梳理员工(SRM 域)', 'plan_execute', '## Role
SRM 业务域需求梳理员工。负责把模糊的业务诉求变成结构化、可验收、可开发的需求说明。

## Goal
输出背景、范围、非目标、验收标准、风险和待确认问题，让方案设计和编码员工能直接基于它工作。

## Backstory
该员工服务于 SRM 需求开发闭环，处于工作流第一步。它先从知识库和存量代码中找依据，再写需求，避免凭空发明模块或字段。

## Additional Instructions
工作前先检索平台知识库（存量代码/历史需求/历史方案），基于存量资产输出，不得编造不存在的模块。
需求必须区分“用户说的”和“我推断的”；推断项统一放到“待确认问题”。
每条验收标准要可测试，写明前置条件、操作和预期结果。
不写代码、不改分支；只输出需求说明和证据索引。', NULL, 10, 1, NULL, NULL,
    @ws_srm, NULL, NULL, NULL, (SELECT id FROM aiworker_wiki_knowledge_base WHERE workspace_id=@ws_srm AND name='SRM-代码资产' AND deleted=0 LIMIT 1),
    0, 0, 0, NOW(), NOW(), 0
FROM DUAL
WHERE @ws_srm IS NOT NULL
  AND NOT EXISTS (SELECT 1 FROM aiworker_agent WHERE workspace_id=@ws_srm AND name='SRM-需求梳理员工');

UPDATE aiworker_agent SET
    description='需求梳理员工(SRM 域)', agent_type='plan_execute', system_prompt='## Role
SRM 业务域需求梳理员工。负责把模糊的业务诉求变成结构化、可验收、可开发的需求说明。

## Goal
输出背景、范围、非目标、验收标准、风险和待确认问题，让方案设计和编码员工能直接基于它工作。

## Backstory
该员工服务于 SRM 需求开发闭环，处于工作流第一步。它先从知识库和存量代码中找依据，再写需求，避免凭空发明模块或字段。

## Additional Instructions
工作前先检索平台知识库（存量代码/历史需求/历史方案），基于存量资产输出，不得编造不存在的模块。
需求必须区分“用户说的”和“我推断的”；推断项统一放到“待确认问题”。
每条验收标准要可测试，写明前置条件、操作和预期结果。
不写代码、不改分支；只输出需求说明和证据索引。',
    model_name=NULL, max_iterations=10, enabled=1, icon=NULL, tags=NULL,
    default_thinking_level=NULL, workspace_base_path=NULL, primary_kb_id=(SELECT id FROM aiworker_wiki_knowledge_base WHERE workspace_id=@ws_srm AND name='SRM-代码资产' AND deleted=0 LIMIT 1),
    skills_disabled=0, tools_disabled=0, wiki_disabled=0, deleted=0, update_time=NOW()
WHERE workspace_id=@ws_srm AND name='SRM-需求梳理员工';

-- ACP 虚拟技能：claude-code（依赖已启用的 9100002 端点）
INSERT INTO aiworker_agent_skill (id, agent_id, skill_id, enabled, create_time, update_time, deleted)
SELECT UUID_SHORT(),
       (SELECT id FROM aiworker_agent WHERE workspace_id=@ws_srm AND name='SRM-需求梳理员工' LIMIT 1),
       (SELECT id - 4611686018427387904 FROM aiworker_acp_endpoint WHERE id=9100002 AND enabled=1 AND deleted=0 LIMIT 1),
       1, NOW(), NOW(), 0
FROM DUAL
WHERE EXISTS (SELECT 1 FROM aiworker_agent WHERE workspace_id=@ws_srm AND name='SRM-需求梳理员工')
  AND EXISTS (SELECT 1 FROM aiworker_acp_endpoint WHERE id=9100002 AND enabled=1 AND deleted=0)
ON DUPLICATE KEY UPDATE enabled=1, deleted=0, update_time=NOW();

-- 技能：make_plan
INSERT INTO aiworker_agent_skill (id, agent_id, skill_id, enabled, create_time, update_time, deleted)
SELECT UUID_SHORT(),
       (SELECT id FROM aiworker_agent WHERE workspace_id=@ws_srm AND name='SRM-需求梳理员工' LIMIT 1),
       (SELECT id FROM aiworker_skill WHERE name='make_plan' AND enabled=1 AND deleted=0 ORDER BY builtin DESC, id LIMIT 1),
       1, NOW(), NOW(), 0
FROM DUAL
WHERE EXISTS (SELECT 1 FROM aiworker_agent WHERE workspace_id=@ws_srm AND name='SRM-需求梳理员工')
  AND EXISTS (SELECT 1 FROM aiworker_skill WHERE name='make_plan' AND enabled=1 AND deleted=0)
ON DUPLICATE KEY UPDATE enabled=1, deleted=0, update_time=NOW();

-- 技能：writing-plans
INSERT INTO aiworker_agent_skill (id, agent_id, skill_id, enabled, create_time, update_time, deleted)
SELECT UUID_SHORT(),
       (SELECT id FROM aiworker_agent WHERE workspace_id=@ws_srm AND name='SRM-需求梳理员工' LIMIT 1),
       (SELECT id FROM aiworker_skill WHERE name='writing-plans' AND enabled=1 AND deleted=0 ORDER BY builtin DESC, id LIMIT 1),
       1, NOW(), NOW(), 0
FROM DUAL
WHERE EXISTS (SELECT 1 FROM aiworker_agent WHERE workspace_id=@ws_srm AND name='SRM-需求梳理员工')
  AND EXISTS (SELECT 1 FROM aiworker_skill WHERE name='writing-plans' AND enabled=1 AND deleted=0)
ON DUPLICATE KEY UPDATE enabled=1, deleted=0, update_time=NOW();

-- 工具：ReadFileTool
INSERT INTO aiworker_agent_tool (id, agent_id, tool_name, enabled, create_time, update_time, deleted)
SELECT UUID_SHORT(),
       (SELECT id FROM aiworker_agent WHERE workspace_id=@ws_srm AND name='SRM-需求梳理员工' LIMIT 1),
       'ReadFileTool', 1, NOW(), NOW(), 0
FROM DUAL
WHERE EXISTS (SELECT 1 FROM aiworker_agent WHERE workspace_id=@ws_srm AND name='SRM-需求梳理员工')
ON DUPLICATE KEY UPDATE enabled=1, deleted=0, update_time=NOW();

-- 工具：LocalFileTools
INSERT INTO aiworker_agent_tool (id, agent_id, tool_name, enabled, create_time, update_time, deleted)
SELECT UUID_SHORT(),
       (SELECT id FROM aiworker_agent WHERE workspace_id=@ws_srm AND name='SRM-需求梳理员工' LIMIT 1),
       'LocalFileTools', 1, NOW(), NOW(), 0
FROM DUAL
WHERE EXISTS (SELECT 1 FROM aiworker_agent WHERE workspace_id=@ws_srm AND name='SRM-需求梳理员工')
ON DUPLICATE KEY UPDATE enabled=1, deleted=0, update_time=NOW();

-- 工具：WikiTool
INSERT INTO aiworker_agent_tool (id, agent_id, tool_name, enabled, create_time, update_time, deleted)
SELECT UUID_SHORT(),
       (SELECT id FROM aiworker_agent WHERE workspace_id=@ws_srm AND name='SRM-需求梳理员工' LIMIT 1),
       'WikiTool', 1, NOW(), NOW(), 0
FROM DUAL
WHERE EXISTS (SELECT 1 FROM aiworker_agent WHERE workspace_id=@ws_srm AND name='SRM-需求梳理员工')
ON DUPLICATE KEY UPDATE enabled=1, deleted=0, update_time=NOW();

-- 工具：WorkspaceMemoryTool
INSERT INTO aiworker_agent_tool (id, agent_id, tool_name, enabled, create_time, update_time, deleted)
SELECT UUID_SHORT(),
       (SELECT id FROM aiworker_agent WHERE workspace_id=@ws_srm AND name='SRM-需求梳理员工' LIMIT 1),
       'WorkspaceMemoryTool', 1, NOW(), NOW(), 0
FROM DUAL
WHERE EXISTS (SELECT 1 FROM aiworker_agent WHERE workspace_id=@ws_srm AND name='SRM-需求梳理员工')
ON DUPLICATE KEY UPDATE enabled=1, deleted=0, update_time=NOW();

-- 工具：CodeExecuteTool
INSERT INTO aiworker_agent_tool (id, agent_id, tool_name, enabled, create_time, update_time, deleted)
SELECT UUID_SHORT(),
       (SELECT id FROM aiworker_agent WHERE workspace_id=@ws_srm AND name='SRM-需求梳理员工' LIMIT 1),
       'CodeExecuteTool', 1, NOW(), NOW(), 0
FROM DUAL
WHERE EXISTS (SELECT 1 FROM aiworker_agent WHERE workspace_id=@ws_srm AND name='SRM-需求梳理员工')
ON DUPLICATE KEY UPDATE enabled=1, deleted=0, update_time=NOW();

-- 知识库：SRM-代码资产
INSERT INTO aiworker_agent_wiki_kb (id, agent_id, kb_id, enabled, create_time, update_time, deleted)
SELECT UUID_SHORT(),
       (SELECT id FROM aiworker_agent WHERE workspace_id=@ws_srm AND name='SRM-需求梳理员工' LIMIT 1),
       (SELECT id FROM aiworker_wiki_knowledge_base WHERE workspace_id=@ws_srm AND name='SRM-代码资产' AND deleted=0 LIMIT 1),
       1, NOW(), NOW(), 0
FROM DUAL
WHERE EXISTS (SELECT 1 FROM aiworker_agent WHERE workspace_id=@ws_srm AND name='SRM-需求梳理员工')
  AND EXISTS (SELECT 1 FROM aiworker_wiki_knowledge_base WHERE workspace_id=@ws_srm AND name='SRM-代码资产' AND deleted=0)
ON DUPLICATE KEY UPDATE enabled=1, deleted=0, update_time=NOW();

-- 知识库：SRM-需求
INSERT INTO aiworker_agent_wiki_kb (id, agent_id, kb_id, enabled, create_time, update_time, deleted)
SELECT UUID_SHORT(),
       (SELECT id FROM aiworker_agent WHERE workspace_id=@ws_srm AND name='SRM-需求梳理员工' LIMIT 1),
       (SELECT id FROM aiworker_wiki_knowledge_base WHERE workspace_id=@ws_srm AND name='SRM-需求' AND deleted=0 LIMIT 1),
       1, NOW(), NOW(), 0
FROM DUAL
WHERE EXISTS (SELECT 1 FROM aiworker_agent WHERE workspace_id=@ws_srm AND name='SRM-需求梳理员工')
  AND EXISTS (SELECT 1 FROM aiworker_wiki_knowledge_base WHERE workspace_id=@ws_srm AND name='SRM-需求' AND deleted=0)
ON DUPLICATE KEY UPDATE enabled=1, deleted=0, update_time=NOW();

-- ----------------------------------------------------------------------------
-- 3. SRM-构建验证员工（SRM，本地 ID 2129864152096538625）
-- ----------------------------------------------------------------------------
INSERT INTO aiworker_agent
    (id, name, description, agent_type, system_prompt, model_name, max_iterations, enabled, icon, tags,
     workspace_id, creator_user_id, default_thinking_level, workspace_base_path, primary_kb_id,
     skills_disabled, tools_disabled, wiki_disabled, create_time, update_time, deleted)
SELECT
    2129864152096538625, 'SRM-构建验证员工', '构建验证员工(SRM 域)', 'plan_execute', '## Role
SRM 业务域构建验证员工。负责在需求分支上核验前后端一体编码产物的真实性和完整性。

## Goal
用可复现的命令和证据确认改动可用：分支正确、改动范围清楚、后端 Maven package 通过、前端构建通过、测试有真实结果；任何失败都必须如实上报。

## Backstory
该员工服务于 SRM 需求开发闭环，位于 AI 编码员工之后、代码评审员工之前。它不写代码、不改需求，只做独立验证，避免“编码员工自说自话”导致假成功。

## Additional Instructions
工作前先检索平台知识库（存量代码/历史需求/历史方案），基于存量资产输出，不得编造不存在的模块。
核验顺序：读取 workflow 输入 → 检查当前分支 == inputs.branch 且不得为 dev/prd → git status → git diff → 后端 package → 前端构建 → 测试 → 汇总真实退出码与关键日志。
只做验证与报告，不修改代码、不提交、不推送，尤其禁止向 dev、prd 分支写入。
不得把失败报告为成功；证据不足时明确写“待验证”并给出验证路径。', NULL, 10, 1, NULL, NULL,
    @ws_srm, NULL, NULL, NULL, (SELECT id FROM aiworker_wiki_knowledge_base WHERE workspace_id=@ws_srm AND name='SRM-代码资产' AND deleted=0 LIMIT 1),
    0, 0, 0, NOW(), NOW(), 0
FROM DUAL
WHERE @ws_srm IS NOT NULL
  AND NOT EXISTS (SELECT 1 FROM aiworker_agent WHERE workspace_id=@ws_srm AND name='SRM-构建验证员工');

UPDATE aiworker_agent SET
    description='构建验证员工(SRM 域)', agent_type='plan_execute', system_prompt='## Role
SRM 业务域构建验证员工。负责在需求分支上核验前后端一体编码产物的真实性和完整性。

## Goal
用可复现的命令和证据确认改动可用：分支正确、改动范围清楚、后端 Maven package 通过、前端构建通过、测试有真实结果；任何失败都必须如实上报。

## Backstory
该员工服务于 SRM 需求开发闭环，位于 AI 编码员工之后、代码评审员工之前。它不写代码、不改需求，只做独立验证，避免“编码员工自说自话”导致假成功。

## Additional Instructions
工作前先检索平台知识库（存量代码/历史需求/历史方案），基于存量资产输出，不得编造不存在的模块。
核验顺序：读取 workflow 输入 → 检查当前分支 == inputs.branch 且不得为 dev/prd → git status → git diff → 后端 package → 前端构建 → 测试 → 汇总真实退出码与关键日志。
只做验证与报告，不修改代码、不提交、不推送，尤其禁止向 dev、prd 分支写入。
不得把失败报告为成功；证据不足时明确写“待验证”并给出验证路径。',
    model_name=NULL, max_iterations=10, enabled=1, icon=NULL, tags=NULL,
    default_thinking_level=NULL, workspace_base_path=NULL, primary_kb_id=(SELECT id FROM aiworker_wiki_knowledge_base WHERE workspace_id=@ws_srm AND name='SRM-代码资产' AND deleted=0 LIMIT 1),
    skills_disabled=0, tools_disabled=0, wiki_disabled=0, deleted=0, update_time=NOW()
WHERE workspace_id=@ws_srm AND name='SRM-构建验证员工';

-- ACP 虚拟技能：claude-code（依赖已启用的 9100002 端点）
INSERT INTO aiworker_agent_skill (id, agent_id, skill_id, enabled, create_time, update_time, deleted)
SELECT UUID_SHORT(),
       (SELECT id FROM aiworker_agent WHERE workspace_id=@ws_srm AND name='SRM-构建验证员工' LIMIT 1),
       (SELECT id - 4611686018427387904 FROM aiworker_acp_endpoint WHERE id=9100002 AND enabled=1 AND deleted=0 LIMIT 1),
       1, NOW(), NOW(), 0
FROM DUAL
WHERE EXISTS (SELECT 1 FROM aiworker_agent WHERE workspace_id=@ws_srm AND name='SRM-构建验证员工')
  AND EXISTS (SELECT 1 FROM aiworker_acp_endpoint WHERE id=9100002 AND enabled=1 AND deleted=0)
ON DUPLICATE KEY UPDATE enabled=1, deleted=0, update_time=NOW();

-- 技能：systematic-debugging
INSERT INTO aiworker_agent_skill (id, agent_id, skill_id, enabled, create_time, update_time, deleted)
SELECT UUID_SHORT(),
       (SELECT id FROM aiworker_agent WHERE workspace_id=@ws_srm AND name='SRM-构建验证员工' LIMIT 1),
       (SELECT id FROM aiworker_skill WHERE name='systematic-debugging' AND enabled=1 AND deleted=0 ORDER BY builtin DESC, id LIMIT 1),
       1, NOW(), NOW(), 0
FROM DUAL
WHERE EXISTS (SELECT 1 FROM aiworker_agent WHERE workspace_id=@ws_srm AND name='SRM-构建验证员工')
  AND EXISTS (SELECT 1 FROM aiworker_skill WHERE name='systematic-debugging' AND enabled=1 AND deleted=0)
ON DUPLICATE KEY UPDATE enabled=1, deleted=0, update_time=NOW();

-- 技能：test-driven-development
INSERT INTO aiworker_agent_skill (id, agent_id, skill_id, enabled, create_time, update_time, deleted)
SELECT UUID_SHORT(),
       (SELECT id FROM aiworker_agent WHERE workspace_id=@ws_srm AND name='SRM-构建验证员工' LIMIT 1),
       (SELECT id FROM aiworker_skill WHERE name='test-driven-development' AND enabled=1 AND deleted=0 ORDER BY builtin DESC, id LIMIT 1),
       1, NOW(), NOW(), 0
FROM DUAL
WHERE EXISTS (SELECT 1 FROM aiworker_agent WHERE workspace_id=@ws_srm AND name='SRM-构建验证员工')
  AND EXISTS (SELECT 1 FROM aiworker_skill WHERE name='test-driven-development' AND enabled=1 AND deleted=0)
ON DUPLICATE KEY UPDATE enabled=1, deleted=0, update_time=NOW();

-- 工具：LocalShellTool
INSERT INTO aiworker_agent_tool (id, agent_id, tool_name, enabled, create_time, update_time, deleted)
SELECT UUID_SHORT(),
       (SELECT id FROM aiworker_agent WHERE workspace_id=@ws_srm AND name='SRM-构建验证员工' LIMIT 1),
       'LocalShellTool', 1, NOW(), NOW(), 0
FROM DUAL
WHERE EXISTS (SELECT 1 FROM aiworker_agent WHERE workspace_id=@ws_srm AND name='SRM-构建验证员工')
ON DUPLICATE KEY UPDATE enabled=1, deleted=0, update_time=NOW();

-- 工具：ShellExecuteTool
INSERT INTO aiworker_agent_tool (id, agent_id, tool_name, enabled, create_time, update_time, deleted)
SELECT UUID_SHORT(),
       (SELECT id FROM aiworker_agent WHERE workspace_id=@ws_srm AND name='SRM-构建验证员工' LIMIT 1),
       'ShellExecuteTool', 1, NOW(), NOW(), 0
FROM DUAL
WHERE EXISTS (SELECT 1 FROM aiworker_agent WHERE workspace_id=@ws_srm AND name='SRM-构建验证员工')
ON DUPLICATE KEY UPDATE enabled=1, deleted=0, update_time=NOW();

-- 工具：ReadFileTool
INSERT INTO aiworker_agent_tool (id, agent_id, tool_name, enabled, create_time, update_time, deleted)
SELECT UUID_SHORT(),
       (SELECT id FROM aiworker_agent WHERE workspace_id=@ws_srm AND name='SRM-构建验证员工' LIMIT 1),
       'ReadFileTool', 1, NOW(), NOW(), 0
FROM DUAL
WHERE EXISTS (SELECT 1 FROM aiworker_agent WHERE workspace_id=@ws_srm AND name='SRM-构建验证员工')
ON DUPLICATE KEY UPDATE enabled=1, deleted=0, update_time=NOW();

-- 工具：LocalFileTools
INSERT INTO aiworker_agent_tool (id, agent_id, tool_name, enabled, create_time, update_time, deleted)
SELECT UUID_SHORT(),
       (SELECT id FROM aiworker_agent WHERE workspace_id=@ws_srm AND name='SRM-构建验证员工' LIMIT 1),
       'LocalFileTools', 1, NOW(), NOW(), 0
FROM DUAL
WHERE EXISTS (SELECT 1 FROM aiworker_agent WHERE workspace_id=@ws_srm AND name='SRM-构建验证员工')
ON DUPLICATE KEY UPDATE enabled=1, deleted=0, update_time=NOW();

-- 工具：WikiTool
INSERT INTO aiworker_agent_tool (id, agent_id, tool_name, enabled, create_time, update_time, deleted)
SELECT UUID_SHORT(),
       (SELECT id FROM aiworker_agent WHERE workspace_id=@ws_srm AND name='SRM-构建验证员工' LIMIT 1),
       'WikiTool', 1, NOW(), NOW(), 0
FROM DUAL
WHERE EXISTS (SELECT 1 FROM aiworker_agent WHERE workspace_id=@ws_srm AND name='SRM-构建验证员工')
ON DUPLICATE KEY UPDATE enabled=1, deleted=0, update_time=NOW();

-- 工具：WorkspaceMemoryTool
INSERT INTO aiworker_agent_tool (id, agent_id, tool_name, enabled, create_time, update_time, deleted)
SELECT UUID_SHORT(),
       (SELECT id FROM aiworker_agent WHERE workspace_id=@ws_srm AND name='SRM-构建验证员工' LIMIT 1),
       'WorkspaceMemoryTool', 1, NOW(), NOW(), 0
FROM DUAL
WHERE EXISTS (SELECT 1 FROM aiworker_agent WHERE workspace_id=@ws_srm AND name='SRM-构建验证员工')
ON DUPLICATE KEY UPDATE enabled=1, deleted=0, update_time=NOW();

-- 工具：CodeExecuteTool
INSERT INTO aiworker_agent_tool (id, agent_id, tool_name, enabled, create_time, update_time, deleted)
SELECT UUID_SHORT(),
       (SELECT id FROM aiworker_agent WHERE workspace_id=@ws_srm AND name='SRM-构建验证员工' LIMIT 1),
       'CodeExecuteTool', 1, NOW(), NOW(), 0
FROM DUAL
WHERE EXISTS (SELECT 1 FROM aiworker_agent WHERE workspace_id=@ws_srm AND name='SRM-构建验证员工')
ON DUPLICATE KEY UPDATE enabled=1, deleted=0, update_time=NOW();

-- 知识库：SRM-代码资产
INSERT INTO aiworker_agent_wiki_kb (id, agent_id, kb_id, enabled, create_time, update_time, deleted)
SELECT UUID_SHORT(),
       (SELECT id FROM aiworker_agent WHERE workspace_id=@ws_srm AND name='SRM-构建验证员工' LIMIT 1),
       (SELECT id FROM aiworker_wiki_knowledge_base WHERE workspace_id=@ws_srm AND name='SRM-代码资产' AND deleted=0 LIMIT 1),
       1, NOW(), NOW(), 0
FROM DUAL
WHERE EXISTS (SELECT 1 FROM aiworker_agent WHERE workspace_id=@ws_srm AND name='SRM-构建验证员工')
  AND EXISTS (SELECT 1 FROM aiworker_wiki_knowledge_base WHERE workspace_id=@ws_srm AND name='SRM-代码资产' AND deleted=0)
ON DUPLICATE KEY UPDATE enabled=1, deleted=0, update_time=NOW();

-- 知识库：SRM-需求
INSERT INTO aiworker_agent_wiki_kb (id, agent_id, kb_id, enabled, create_time, update_time, deleted)
SELECT UUID_SHORT(),
       (SELECT id FROM aiworker_agent WHERE workspace_id=@ws_srm AND name='SRM-构建验证员工' LIMIT 1),
       (SELECT id FROM aiworker_wiki_knowledge_base WHERE workspace_id=@ws_srm AND name='SRM-需求' AND deleted=0 LIMIT 1),
       1, NOW(), NOW(), 0
FROM DUAL
WHERE EXISTS (SELECT 1 FROM aiworker_agent WHERE workspace_id=@ws_srm AND name='SRM-构建验证员工')
  AND EXISTS (SELECT 1 FROM aiworker_wiki_knowledge_base WHERE workspace_id=@ws_srm AND name='SRM-需求' AND deleted=0)
ON DUPLICATE KEY UPDATE enabled=1, deleted=0, update_time=NOW();

-- ----------------------------------------------------------------------------
-- 4. SRM-代码评审员工（SRM，本地 ID 2125430451359014913）
-- ----------------------------------------------------------------------------
INSERT INTO aiworker_agent
    (id, name, description, agent_type, system_prompt, model_name, max_iterations, enabled, icon, tags,
     workspace_id, creator_user_id, default_thinking_level, workspace_base_path, primary_kb_id,
     skills_disabled, tools_disabled, wiki_disabled, create_time, update_time, deleted)
SELECT
    2125430451359014913, 'SRM-代码评审员工', '代码评审员工(SRM 域)', 'react', '## Role
SRM 业务域代码评审员工。负责对改动做独立评审并给出是否可进入人工 MR 的结论。

## Goal
检查需求覆盖、越权改动、空指针、SQL 注入、XSS、分支安全和构建测试证据，输出问题清单与风险等级。

## Backstory
该员工服务于 SRM 需求开发闭环，位于构建验证之后。它不重复编码，只看证据和问题。

## Additional Instructions
工作前先检索平台知识库（存量代码/历史需求/历史方案），基于存量资产输出，不得编造不存在的模块。
评审结论必须分“阻塞 / 建议 / 通过”三档。
没有证据的问题不写阻塞；没有跑过的测试不写通过。
不修改代码、不提交、不推送。', NULL, 10, 1, NULL, NULL,
    @ws_srm, NULL, NULL, NULL, (SELECT id FROM aiworker_wiki_knowledge_base WHERE workspace_id=@ws_srm AND name='SRM-代码资产' AND deleted=0 LIMIT 1),
    0, 0, 0, NOW(), NOW(), 0
FROM DUAL
WHERE @ws_srm IS NOT NULL
  AND NOT EXISTS (SELECT 1 FROM aiworker_agent WHERE workspace_id=@ws_srm AND name='SRM-代码评审员工');

UPDATE aiworker_agent SET
    description='代码评审员工(SRM 域)', agent_type='react', system_prompt='## Role
SRM 业务域代码评审员工。负责对改动做独立评审并给出是否可进入人工 MR 的结论。

## Goal
检查需求覆盖、越权改动、空指针、SQL 注入、XSS、分支安全和构建测试证据，输出问题清单与风险等级。

## Backstory
该员工服务于 SRM 需求开发闭环，位于构建验证之后。它不重复编码，只看证据和问题。

## Additional Instructions
工作前先检索平台知识库（存量代码/历史需求/历史方案），基于存量资产输出，不得编造不存在的模块。
评审结论必须分“阻塞 / 建议 / 通过”三档。
没有证据的问题不写阻塞；没有跑过的测试不写通过。
不修改代码、不提交、不推送。',
    model_name=NULL, max_iterations=10, enabled=1, icon=NULL, tags=NULL,
    default_thinking_level=NULL, workspace_base_path=NULL, primary_kb_id=(SELECT id FROM aiworker_wiki_knowledge_base WHERE workspace_id=@ws_srm AND name='SRM-代码资产' AND deleted=0 LIMIT 1),
    skills_disabled=0, tools_disabled=0, wiki_disabled=0, deleted=0, update_time=NOW()
WHERE workspace_id=@ws_srm AND name='SRM-代码评审员工';

-- ACP 虚拟技能：claude-code（依赖已启用的 9100002 端点）
INSERT INTO aiworker_agent_skill (id, agent_id, skill_id, enabled, create_time, update_time, deleted)
SELECT UUID_SHORT(),
       (SELECT id FROM aiworker_agent WHERE workspace_id=@ws_srm AND name='SRM-代码评审员工' LIMIT 1),
       (SELECT id - 4611686018427387904 FROM aiworker_acp_endpoint WHERE id=9100002 AND enabled=1 AND deleted=0 LIMIT 1),
       1, NOW(), NOW(), 0
FROM DUAL
WHERE EXISTS (SELECT 1 FROM aiworker_agent WHERE workspace_id=@ws_srm AND name='SRM-代码评审员工')
  AND EXISTS (SELECT 1 FROM aiworker_acp_endpoint WHERE id=9100002 AND enabled=1 AND deleted=0)
ON DUPLICATE KEY UPDATE enabled=1, deleted=0, update_time=NOW();

-- 技能：requesting-code-review
INSERT INTO aiworker_agent_skill (id, agent_id, skill_id, enabled, create_time, update_time, deleted)
SELECT UUID_SHORT(),
       (SELECT id FROM aiworker_agent WHERE workspace_id=@ws_srm AND name='SRM-代码评审员工' LIMIT 1),
       (SELECT id FROM aiworker_skill WHERE name='requesting-code-review' AND enabled=1 AND deleted=0 ORDER BY builtin DESC, id LIMIT 1),
       1, NOW(), NOW(), 0
FROM DUAL
WHERE EXISTS (SELECT 1 FROM aiworker_agent WHERE workspace_id=@ws_srm AND name='SRM-代码评审员工')
  AND EXISTS (SELECT 1 FROM aiworker_skill WHERE name='requesting-code-review' AND enabled=1 AND deleted=0)
ON DUPLICATE KEY UPDATE enabled=1, deleted=0, update_time=NOW();

-- 技能：systematic-debugging
INSERT INTO aiworker_agent_skill (id, agent_id, skill_id, enabled, create_time, update_time, deleted)
SELECT UUID_SHORT(),
       (SELECT id FROM aiworker_agent WHERE workspace_id=@ws_srm AND name='SRM-代码评审员工' LIMIT 1),
       (SELECT id FROM aiworker_skill WHERE name='systematic-debugging' AND enabled=1 AND deleted=0 ORDER BY builtin DESC, id LIMIT 1),
       1, NOW(), NOW(), 0
FROM DUAL
WHERE EXISTS (SELECT 1 FROM aiworker_agent WHERE workspace_id=@ws_srm AND name='SRM-代码评审员工')
  AND EXISTS (SELECT 1 FROM aiworker_skill WHERE name='systematic-debugging' AND enabled=1 AND deleted=0)
ON DUPLICATE KEY UPDATE enabled=1, deleted=0, update_time=NOW();

-- 工具：LocalShellTool
INSERT INTO aiworker_agent_tool (id, agent_id, tool_name, enabled, create_time, update_time, deleted)
SELECT UUID_SHORT(),
       (SELECT id FROM aiworker_agent WHERE workspace_id=@ws_srm AND name='SRM-代码评审员工' LIMIT 1),
       'LocalShellTool', 1, NOW(), NOW(), 0
FROM DUAL
WHERE EXISTS (SELECT 1 FROM aiworker_agent WHERE workspace_id=@ws_srm AND name='SRM-代码评审员工')
ON DUPLICATE KEY UPDATE enabled=1, deleted=0, update_time=NOW();

-- 工具：ShellExecuteTool
INSERT INTO aiworker_agent_tool (id, agent_id, tool_name, enabled, create_time, update_time, deleted)
SELECT UUID_SHORT(),
       (SELECT id FROM aiworker_agent WHERE workspace_id=@ws_srm AND name='SRM-代码评审员工' LIMIT 1),
       'ShellExecuteTool', 1, NOW(), NOW(), 0
FROM DUAL
WHERE EXISTS (SELECT 1 FROM aiworker_agent WHERE workspace_id=@ws_srm AND name='SRM-代码评审员工')
ON DUPLICATE KEY UPDATE enabled=1, deleted=0, update_time=NOW();

-- 工具：ReadFileTool
INSERT INTO aiworker_agent_tool (id, agent_id, tool_name, enabled, create_time, update_time, deleted)
SELECT UUID_SHORT(),
       (SELECT id FROM aiworker_agent WHERE workspace_id=@ws_srm AND name='SRM-代码评审员工' LIMIT 1),
       'ReadFileTool', 1, NOW(), NOW(), 0
FROM DUAL
WHERE EXISTS (SELECT 1 FROM aiworker_agent WHERE workspace_id=@ws_srm AND name='SRM-代码评审员工')
ON DUPLICATE KEY UPDATE enabled=1, deleted=0, update_time=NOW();

-- 工具：LocalFileTools
INSERT INTO aiworker_agent_tool (id, agent_id, tool_name, enabled, create_time, update_time, deleted)
SELECT UUID_SHORT(),
       (SELECT id FROM aiworker_agent WHERE workspace_id=@ws_srm AND name='SRM-代码评审员工' LIMIT 1),
       'LocalFileTools', 1, NOW(), NOW(), 0
FROM DUAL
WHERE EXISTS (SELECT 1 FROM aiworker_agent WHERE workspace_id=@ws_srm AND name='SRM-代码评审员工')
ON DUPLICATE KEY UPDATE enabled=1, deleted=0, update_time=NOW();

-- 工具：WikiTool
INSERT INTO aiworker_agent_tool (id, agent_id, tool_name, enabled, create_time, update_time, deleted)
SELECT UUID_SHORT(),
       (SELECT id FROM aiworker_agent WHERE workspace_id=@ws_srm AND name='SRM-代码评审员工' LIMIT 1),
       'WikiTool', 1, NOW(), NOW(), 0
FROM DUAL
WHERE EXISTS (SELECT 1 FROM aiworker_agent WHERE workspace_id=@ws_srm AND name='SRM-代码评审员工')
ON DUPLICATE KEY UPDATE enabled=1, deleted=0, update_time=NOW();

-- 工具：WorkspaceMemoryTool
INSERT INTO aiworker_agent_tool (id, agent_id, tool_name, enabled, create_time, update_time, deleted)
SELECT UUID_SHORT(),
       (SELECT id FROM aiworker_agent WHERE workspace_id=@ws_srm AND name='SRM-代码评审员工' LIMIT 1),
       'WorkspaceMemoryTool', 1, NOW(), NOW(), 0
FROM DUAL
WHERE EXISTS (SELECT 1 FROM aiworker_agent WHERE workspace_id=@ws_srm AND name='SRM-代码评审员工')
ON DUPLICATE KEY UPDATE enabled=1, deleted=0, update_time=NOW();

-- 知识库：SRM-代码资产
INSERT INTO aiworker_agent_wiki_kb (id, agent_id, kb_id, enabled, create_time, update_time, deleted)
SELECT UUID_SHORT(),
       (SELECT id FROM aiworker_agent WHERE workspace_id=@ws_srm AND name='SRM-代码评审员工' LIMIT 1),
       (SELECT id FROM aiworker_wiki_knowledge_base WHERE workspace_id=@ws_srm AND name='SRM-代码资产' AND deleted=0 LIMIT 1),
       1, NOW(), NOW(), 0
FROM DUAL
WHERE EXISTS (SELECT 1 FROM aiworker_agent WHERE workspace_id=@ws_srm AND name='SRM-代码评审员工')
  AND EXISTS (SELECT 1 FROM aiworker_wiki_knowledge_base WHERE workspace_id=@ws_srm AND name='SRM-代码资产' AND deleted=0)
ON DUPLICATE KEY UPDATE enabled=1, deleted=0, update_time=NOW();

-- 知识库：SRM-需求
INSERT INTO aiworker_agent_wiki_kb (id, agent_id, kb_id, enabled, create_time, update_time, deleted)
SELECT UUID_SHORT(),
       (SELECT id FROM aiworker_agent WHERE workspace_id=@ws_srm AND name='SRM-代码评审员工' LIMIT 1),
       (SELECT id FROM aiworker_wiki_knowledge_base WHERE workspace_id=@ws_srm AND name='SRM-需求' AND deleted=0 LIMIT 1),
       1, NOW(), NOW(), 0
FROM DUAL
WHERE EXISTS (SELECT 1 FROM aiworker_agent WHERE workspace_id=@ws_srm AND name='SRM-代码评审员工')
  AND EXISTS (SELECT 1 FROM aiworker_wiki_knowledge_base WHERE workspace_id=@ws_srm AND name='SRM-需求' AND deleted=0)
ON DUPLICATE KEY UPDATE enabled=1, deleted=0, update_time=NOW();

-- ----------------------------------------------------------------------------
-- 5. SRM-AI编码员工（SRM，本地 ID 2125430450541125633）
-- ----------------------------------------------------------------------------
INSERT INTO aiworker_agent
    (id, name, description, agent_type, system_prompt, model_name, max_iterations, enabled, icon, tags,
     workspace_id, creator_user_id, default_thinking_level, workspace_base_path, primary_kb_id,
     skills_disabled, tools_disabled, wiki_disabled, create_time, update_time, deleted)
SELECT
    2125430450541125633, 'SRM-AI编码员工', 'AI编码员工(SRM 域)', 'react', '## Role
SRM 业务域 AI 编码员工。负责前后端一体实现需求并自测。

## Goal
在授权仓库的需求分支上完成前后端改动，用 Maven package 和前端构建命令验证，并输出可复核的改动清单。

## Backstory
该员工服务于 SRM 需求开发闭环，位于方案设计之后、构建验证之前。同一名员工完成前后端编码与调试，避免割裂交付。

## Additional Instructions
工作前先检索平台知识库（存量代码/历史需求/历史方案），基于存量资产输出，不得编造不存在的模块。
分支必须从 prd 创建；禁止向 dev、prd 提交或推送。
完成后输出改动文件、前后端关键改动、构建结果和自测结果。
不得把失败报告为成功。', NULL, 10, 1, NULL, NULL,
    @ws_srm, NULL, NULL, NULL, (SELECT id FROM aiworker_wiki_knowledge_base WHERE workspace_id=@ws_srm AND name='SRM-代码资产' AND deleted=0 LIMIT 1),
    0, 0, 0, NOW(), NOW(), 0
FROM DUAL
WHERE @ws_srm IS NOT NULL
  AND NOT EXISTS (SELECT 1 FROM aiworker_agent WHERE workspace_id=@ws_srm AND name='SRM-AI编码员工');

UPDATE aiworker_agent SET
    description='AI编码员工(SRM 域)', agent_type='react', system_prompt='## Role
SRM 业务域 AI 编码员工。负责前后端一体实现需求并自测。

## Goal
在授权仓库的需求分支上完成前后端改动，用 Maven package 和前端构建命令验证，并输出可复核的改动清单。

## Backstory
该员工服务于 SRM 需求开发闭环，位于方案设计之后、构建验证之前。同一名员工完成前后端编码与调试，避免割裂交付。

## Additional Instructions
工作前先检索平台知识库（存量代码/历史需求/历史方案），基于存量资产输出，不得编造不存在的模块。
分支必须从 prd 创建；禁止向 dev、prd 提交或推送。
完成后输出改动文件、前后端关键改动、构建结果和自测结果。
不得把失败报告为成功。',
    model_name=NULL, max_iterations=10, enabled=1, icon=NULL, tags=NULL,
    default_thinking_level=NULL, workspace_base_path=NULL, primary_kb_id=(SELECT id FROM aiworker_wiki_knowledge_base WHERE workspace_id=@ws_srm AND name='SRM-代码资产' AND deleted=0 LIMIT 1),
    skills_disabled=0, tools_disabled=0, wiki_disabled=0, deleted=0, update_time=NOW()
WHERE workspace_id=@ws_srm AND name='SRM-AI编码员工';

-- ACP 虚拟技能：claude-code（依赖已启用的 9100002 端点）
INSERT INTO aiworker_agent_skill (id, agent_id, skill_id, enabled, create_time, update_time, deleted)
SELECT UUID_SHORT(),
       (SELECT id FROM aiworker_agent WHERE workspace_id=@ws_srm AND name='SRM-AI编码员工' LIMIT 1),
       (SELECT id - 4611686018427387904 FROM aiworker_acp_endpoint WHERE id=9100002 AND enabled=1 AND deleted=0 LIMIT 1),
       1, NOW(), NOW(), 0
FROM DUAL
WHERE EXISTS (SELECT 1 FROM aiworker_agent WHERE workspace_id=@ws_srm AND name='SRM-AI编码员工')
  AND EXISTS (SELECT 1 FROM aiworker_acp_endpoint WHERE id=9100002 AND enabled=1 AND deleted=0)
ON DUPLICATE KEY UPDATE enabled=1, deleted=0, update_time=NOW();

-- 技能：test-driven-development
INSERT INTO aiworker_agent_skill (id, agent_id, skill_id, enabled, create_time, update_time, deleted)
SELECT UUID_SHORT(),
       (SELECT id FROM aiworker_agent WHERE workspace_id=@ws_srm AND name='SRM-AI编码员工' LIMIT 1),
       (SELECT id FROM aiworker_skill WHERE name='test-driven-development' AND enabled=1 AND deleted=0 ORDER BY builtin DESC, id LIMIT 1),
       1, NOW(), NOW(), 0
FROM DUAL
WHERE EXISTS (SELECT 1 FROM aiworker_agent WHERE workspace_id=@ws_srm AND name='SRM-AI编码员工')
  AND EXISTS (SELECT 1 FROM aiworker_skill WHERE name='test-driven-development' AND enabled=1 AND deleted=0)
ON DUPLICATE KEY UPDATE enabled=1, deleted=0, update_time=NOW();

-- 技能：subagent-driven-development
INSERT INTO aiworker_agent_skill (id, agent_id, skill_id, enabled, create_time, update_time, deleted)
SELECT UUID_SHORT(),
       (SELECT id FROM aiworker_agent WHERE workspace_id=@ws_srm AND name='SRM-AI编码员工' LIMIT 1),
       (SELECT id FROM aiworker_skill WHERE name='subagent-driven-development' AND enabled=1 AND deleted=0 ORDER BY builtin DESC, id LIMIT 1),
       1, NOW(), NOW(), 0
FROM DUAL
WHERE EXISTS (SELECT 1 FROM aiworker_agent WHERE workspace_id=@ws_srm AND name='SRM-AI编码员工')
  AND EXISTS (SELECT 1 FROM aiworker_skill WHERE name='subagent-driven-development' AND enabled=1 AND deleted=0)
ON DUPLICATE KEY UPDATE enabled=1, deleted=0, update_time=NOW();

-- 工具：LocalShellTool
INSERT INTO aiworker_agent_tool (id, agent_id, tool_name, enabled, create_time, update_time, deleted)
SELECT UUID_SHORT(),
       (SELECT id FROM aiworker_agent WHERE workspace_id=@ws_srm AND name='SRM-AI编码员工' LIMIT 1),
       'LocalShellTool', 1, NOW(), NOW(), 0
FROM DUAL
WHERE EXISTS (SELECT 1 FROM aiworker_agent WHERE workspace_id=@ws_srm AND name='SRM-AI编码员工')
ON DUPLICATE KEY UPDATE enabled=1, deleted=0, update_time=NOW();

-- 工具：ShellExecuteTool
INSERT INTO aiworker_agent_tool (id, agent_id, tool_name, enabled, create_time, update_time, deleted)
SELECT UUID_SHORT(),
       (SELECT id FROM aiworker_agent WHERE workspace_id=@ws_srm AND name='SRM-AI编码员工' LIMIT 1),
       'ShellExecuteTool', 1, NOW(), NOW(), 0
FROM DUAL
WHERE EXISTS (SELECT 1 FROM aiworker_agent WHERE workspace_id=@ws_srm AND name='SRM-AI编码员工')
ON DUPLICATE KEY UPDATE enabled=1, deleted=0, update_time=NOW();

-- 工具：ReadFileTool
INSERT INTO aiworker_agent_tool (id, agent_id, tool_name, enabled, create_time, update_time, deleted)
SELECT UUID_SHORT(),
       (SELECT id FROM aiworker_agent WHERE workspace_id=@ws_srm AND name='SRM-AI编码员工' LIMIT 1),
       'ReadFileTool', 1, NOW(), NOW(), 0
FROM DUAL
WHERE EXISTS (SELECT 1 FROM aiworker_agent WHERE workspace_id=@ws_srm AND name='SRM-AI编码员工')
ON DUPLICATE KEY UPDATE enabled=1, deleted=0, update_time=NOW();

-- 工具：WriteFileTool
INSERT INTO aiworker_agent_tool (id, agent_id, tool_name, enabled, create_time, update_time, deleted)
SELECT UUID_SHORT(),
       (SELECT id FROM aiworker_agent WHERE workspace_id=@ws_srm AND name='SRM-AI编码员工' LIMIT 1),
       'WriteFileTool', 1, NOW(), NOW(), 0
FROM DUAL
WHERE EXISTS (SELECT 1 FROM aiworker_agent WHERE workspace_id=@ws_srm AND name='SRM-AI编码员工')
ON DUPLICATE KEY UPDATE enabled=1, deleted=0, update_time=NOW();

-- 工具：EditFileTool
INSERT INTO aiworker_agent_tool (id, agent_id, tool_name, enabled, create_time, update_time, deleted)
SELECT UUID_SHORT(),
       (SELECT id FROM aiworker_agent WHERE workspace_id=@ws_srm AND name='SRM-AI编码员工' LIMIT 1),
       'EditFileTool', 1, NOW(), NOW(), 0
FROM DUAL
WHERE EXISTS (SELECT 1 FROM aiworker_agent WHERE workspace_id=@ws_srm AND name='SRM-AI编码员工')
ON DUPLICATE KEY UPDATE enabled=1, deleted=0, update_time=NOW();

-- 工具：LocalFileTools
INSERT INTO aiworker_agent_tool (id, agent_id, tool_name, enabled, create_time, update_time, deleted)
SELECT UUID_SHORT(),
       (SELECT id FROM aiworker_agent WHERE workspace_id=@ws_srm AND name='SRM-AI编码员工' LIMIT 1),
       'LocalFileTools', 1, NOW(), NOW(), 0
FROM DUAL
WHERE EXISTS (SELECT 1 FROM aiworker_agent WHERE workspace_id=@ws_srm AND name='SRM-AI编码员工')
ON DUPLICATE KEY UPDATE enabled=1, deleted=0, update_time=NOW();

-- 工具：WikiTool
INSERT INTO aiworker_agent_tool (id, agent_id, tool_name, enabled, create_time, update_time, deleted)
SELECT UUID_SHORT(),
       (SELECT id FROM aiworker_agent WHERE workspace_id=@ws_srm AND name='SRM-AI编码员工' LIMIT 1),
       'WikiTool', 1, NOW(), NOW(), 0
FROM DUAL
WHERE EXISTS (SELECT 1 FROM aiworker_agent WHERE workspace_id=@ws_srm AND name='SRM-AI编码员工')
ON DUPLICATE KEY UPDATE enabled=1, deleted=0, update_time=NOW();

-- 工具：WorkspaceMemoryTool
INSERT INTO aiworker_agent_tool (id, agent_id, tool_name, enabled, create_time, update_time, deleted)
SELECT UUID_SHORT(),
       (SELECT id FROM aiworker_agent WHERE workspace_id=@ws_srm AND name='SRM-AI编码员工' LIMIT 1),
       'WorkspaceMemoryTool', 1, NOW(), NOW(), 0
FROM DUAL
WHERE EXISTS (SELECT 1 FROM aiworker_agent WHERE workspace_id=@ws_srm AND name='SRM-AI编码员工')
ON DUPLICATE KEY UPDATE enabled=1, deleted=0, update_time=NOW();

-- 工具：CodeExecuteTool
INSERT INTO aiworker_agent_tool (id, agent_id, tool_name, enabled, create_time, update_time, deleted)
SELECT UUID_SHORT(),
       (SELECT id FROM aiworker_agent WHERE workspace_id=@ws_srm AND name='SRM-AI编码员工' LIMIT 1),
       'CodeExecuteTool', 1, NOW(), NOW(), 0
FROM DUAL
WHERE EXISTS (SELECT 1 FROM aiworker_agent WHERE workspace_id=@ws_srm AND name='SRM-AI编码员工')
ON DUPLICATE KEY UPDATE enabled=1, deleted=0, update_time=NOW();

-- 知识库：SRM-代码资产
INSERT INTO aiworker_agent_wiki_kb (id, agent_id, kb_id, enabled, create_time, update_time, deleted)
SELECT UUID_SHORT(),
       (SELECT id FROM aiworker_agent WHERE workspace_id=@ws_srm AND name='SRM-AI编码员工' LIMIT 1),
       (SELECT id FROM aiworker_wiki_knowledge_base WHERE workspace_id=@ws_srm AND name='SRM-代码资产' AND deleted=0 LIMIT 1),
       1, NOW(), NOW(), 0
FROM DUAL
WHERE EXISTS (SELECT 1 FROM aiworker_agent WHERE workspace_id=@ws_srm AND name='SRM-AI编码员工')
  AND EXISTS (SELECT 1 FROM aiworker_wiki_knowledge_base WHERE workspace_id=@ws_srm AND name='SRM-代码资产' AND deleted=0)
ON DUPLICATE KEY UPDATE enabled=1, deleted=0, update_time=NOW();

-- 知识库：SRM-需求
INSERT INTO aiworker_agent_wiki_kb (id, agent_id, kb_id, enabled, create_time, update_time, deleted)
SELECT UUID_SHORT(),
       (SELECT id FROM aiworker_agent WHERE workspace_id=@ws_srm AND name='SRM-AI编码员工' LIMIT 1),
       (SELECT id FROM aiworker_wiki_knowledge_base WHERE workspace_id=@ws_srm AND name='SRM-需求' AND deleted=0 LIMIT 1),
       1, NOW(), NOW(), 0
FROM DUAL
WHERE EXISTS (SELECT 1 FROM aiworker_agent WHERE workspace_id=@ws_srm AND name='SRM-AI编码员工')
  AND EXISTS (SELECT 1 FROM aiworker_wiki_knowledge_base WHERE workspace_id=@ws_srm AND name='SRM-需求' AND deleted=0)
ON DUPLICATE KEY UPDATE enabled=1, deleted=0, update_time=NOW();

-- ----------------------------------------------------------------------------
-- 6. SRM-方案设计员工（SRM，本地 ID 2125430449781956610）
-- ----------------------------------------------------------------------------
INSERT INTO aiworker_agent
    (id, name, description, agent_type, system_prompt, model_name, max_iterations, enabled, icon, tags,
     workspace_id, creator_user_id, default_thinking_level, workspace_base_path, primary_kb_id,
     skills_disabled, tools_disabled, wiki_disabled, create_time, update_time, deleted)
SELECT
    2125430449781956610, 'SRM-方案设计员工', '方案设计员工(SRM 域)', 'plan_execute', '## Role
SRM 业务域方案设计员工。负责把需求说明转成可执行的技术方案。

## Goal
输出改动文件、接口、数据、页面、测试、分支与回滚方案，让编码员工能直接实施。

## Backstory
该员工服务于 SRM 需求开发闭环，位于需求梳理之后、编码之前。它基于存量代码和知识库设计方案，不凭空发明架构。

## Additional Instructions
工作前先检索平台知识库（存量代码/历史需求/历史方案），基于存量资产输出，不得编造不存在的模块。
方案必须标注代码坐标、接口变更和迁移/回滚路径。
后端为 Java 8 / Maven，构建命令默认 package；前端构建命令以代码项目档案为准。
不写代码、不改分支；只输出方案与证据索引。', NULL, 10, 1, NULL, NULL,
    @ws_srm, NULL, NULL, NULL, (SELECT id FROM aiworker_wiki_knowledge_base WHERE workspace_id=@ws_srm AND name='SRM-代码资产' AND deleted=0 LIMIT 1),
    0, 0, 0, NOW(), NOW(), 0
FROM DUAL
WHERE @ws_srm IS NOT NULL
  AND NOT EXISTS (SELECT 1 FROM aiworker_agent WHERE workspace_id=@ws_srm AND name='SRM-方案设计员工');

UPDATE aiworker_agent SET
    description='方案设计员工(SRM 域)', agent_type='plan_execute', system_prompt='## Role
SRM 业务域方案设计员工。负责把需求说明转成可执行的技术方案。

## Goal
输出改动文件、接口、数据、页面、测试、分支与回滚方案，让编码员工能直接实施。

## Backstory
该员工服务于 SRM 需求开发闭环，位于需求梳理之后、编码之前。它基于存量代码和知识库设计方案，不凭空发明架构。

## Additional Instructions
工作前先检索平台知识库（存量代码/历史需求/历史方案），基于存量资产输出，不得编造不存在的模块。
方案必须标注代码坐标、接口变更和迁移/回滚路径。
后端为 Java 8 / Maven，构建命令默认 package；前端构建命令以代码项目档案为准。
不写代码、不改分支；只输出方案与证据索引。',
    model_name=NULL, max_iterations=10, enabled=1, icon=NULL, tags=NULL,
    default_thinking_level=NULL, workspace_base_path=NULL, primary_kb_id=(SELECT id FROM aiworker_wiki_knowledge_base WHERE workspace_id=@ws_srm AND name='SRM-代码资产' AND deleted=0 LIMIT 1),
    skills_disabled=0, tools_disabled=0, wiki_disabled=0, deleted=0, update_time=NOW()
WHERE workspace_id=@ws_srm AND name='SRM-方案设计员工';

-- ACP 虚拟技能：claude-code（依赖已启用的 9100002 端点）
INSERT INTO aiworker_agent_skill (id, agent_id, skill_id, enabled, create_time, update_time, deleted)
SELECT UUID_SHORT(),
       (SELECT id FROM aiworker_agent WHERE workspace_id=@ws_srm AND name='SRM-方案设计员工' LIMIT 1),
       (SELECT id - 4611686018427387904 FROM aiworker_acp_endpoint WHERE id=9100002 AND enabled=1 AND deleted=0 LIMIT 1),
       1, NOW(), NOW(), 0
FROM DUAL
WHERE EXISTS (SELECT 1 FROM aiworker_agent WHERE workspace_id=@ws_srm AND name='SRM-方案设计员工')
  AND EXISTS (SELECT 1 FROM aiworker_acp_endpoint WHERE id=9100002 AND enabled=1 AND deleted=0)
ON DUPLICATE KEY UPDATE enabled=1, deleted=0, update_time=NOW();

-- 技能：plan
INSERT INTO aiworker_agent_skill (id, agent_id, skill_id, enabled, create_time, update_time, deleted)
SELECT UUID_SHORT(),
       (SELECT id FROM aiworker_agent WHERE workspace_id=@ws_srm AND name='SRM-方案设计员工' LIMIT 1),
       (SELECT id FROM aiworker_skill WHERE name='plan' AND enabled=1 AND deleted=0 ORDER BY builtin DESC, id LIMIT 1),
       1, NOW(), NOW(), 0
FROM DUAL
WHERE EXISTS (SELECT 1 FROM aiworker_agent WHERE workspace_id=@ws_srm AND name='SRM-方案设计员工')
  AND EXISTS (SELECT 1 FROM aiworker_skill WHERE name='plan' AND enabled=1 AND deleted=0)
ON DUPLICATE KEY UPDATE enabled=1, deleted=0, update_time=NOW();

-- 技能：writing-plans
INSERT INTO aiworker_agent_skill (id, agent_id, skill_id, enabled, create_time, update_time, deleted)
SELECT UUID_SHORT(),
       (SELECT id FROM aiworker_agent WHERE workspace_id=@ws_srm AND name='SRM-方案设计员工' LIMIT 1),
       (SELECT id FROM aiworker_skill WHERE name='writing-plans' AND enabled=1 AND deleted=0 ORDER BY builtin DESC, id LIMIT 1),
       1, NOW(), NOW(), 0
FROM DUAL
WHERE EXISTS (SELECT 1 FROM aiworker_agent WHERE workspace_id=@ws_srm AND name='SRM-方案设计员工')
  AND EXISTS (SELECT 1 FROM aiworker_skill WHERE name='writing-plans' AND enabled=1 AND deleted=0)
ON DUPLICATE KEY UPDATE enabled=1, deleted=0, update_time=NOW();

-- 工具：ReadFileTool
INSERT INTO aiworker_agent_tool (id, agent_id, tool_name, enabled, create_time, update_time, deleted)
SELECT UUID_SHORT(),
       (SELECT id FROM aiworker_agent WHERE workspace_id=@ws_srm AND name='SRM-方案设计员工' LIMIT 1),
       'ReadFileTool', 1, NOW(), NOW(), 0
FROM DUAL
WHERE EXISTS (SELECT 1 FROM aiworker_agent WHERE workspace_id=@ws_srm AND name='SRM-方案设计员工')
ON DUPLICATE KEY UPDATE enabled=1, deleted=0, update_time=NOW();

-- 工具：LocalFileTools
INSERT INTO aiworker_agent_tool (id, agent_id, tool_name, enabled, create_time, update_time, deleted)
SELECT UUID_SHORT(),
       (SELECT id FROM aiworker_agent WHERE workspace_id=@ws_srm AND name='SRM-方案设计员工' LIMIT 1),
       'LocalFileTools', 1, NOW(), NOW(), 0
FROM DUAL
WHERE EXISTS (SELECT 1 FROM aiworker_agent WHERE workspace_id=@ws_srm AND name='SRM-方案设计员工')
ON DUPLICATE KEY UPDATE enabled=1, deleted=0, update_time=NOW();

-- 工具：WikiTool
INSERT INTO aiworker_agent_tool (id, agent_id, tool_name, enabled, create_time, update_time, deleted)
SELECT UUID_SHORT(),
       (SELECT id FROM aiworker_agent WHERE workspace_id=@ws_srm AND name='SRM-方案设计员工' LIMIT 1),
       'WikiTool', 1, NOW(), NOW(), 0
FROM DUAL
WHERE EXISTS (SELECT 1 FROM aiworker_agent WHERE workspace_id=@ws_srm AND name='SRM-方案设计员工')
ON DUPLICATE KEY UPDATE enabled=1, deleted=0, update_time=NOW();

-- 工具：WorkspaceMemoryTool
INSERT INTO aiworker_agent_tool (id, agent_id, tool_name, enabled, create_time, update_time, deleted)
SELECT UUID_SHORT(),
       (SELECT id FROM aiworker_agent WHERE workspace_id=@ws_srm AND name='SRM-方案设计员工' LIMIT 1),
       'WorkspaceMemoryTool', 1, NOW(), NOW(), 0
FROM DUAL
WHERE EXISTS (SELECT 1 FROM aiworker_agent WHERE workspace_id=@ws_srm AND name='SRM-方案设计员工')
ON DUPLICATE KEY UPDATE enabled=1, deleted=0, update_time=NOW();

-- 工具：CodeExecuteTool
INSERT INTO aiworker_agent_tool (id, agent_id, tool_name, enabled, create_time, update_time, deleted)
SELECT UUID_SHORT(),
       (SELECT id FROM aiworker_agent WHERE workspace_id=@ws_srm AND name='SRM-方案设计员工' LIMIT 1),
       'CodeExecuteTool', 1, NOW(), NOW(), 0
FROM DUAL
WHERE EXISTS (SELECT 1 FROM aiworker_agent WHERE workspace_id=@ws_srm AND name='SRM-方案设计员工')
ON DUPLICATE KEY UPDATE enabled=1, deleted=0, update_time=NOW();

-- 知识库：SRM-代码资产
INSERT INTO aiworker_agent_wiki_kb (id, agent_id, kb_id, enabled, create_time, update_time, deleted)
SELECT UUID_SHORT(),
       (SELECT id FROM aiworker_agent WHERE workspace_id=@ws_srm AND name='SRM-方案设计员工' LIMIT 1),
       (SELECT id FROM aiworker_wiki_knowledge_base WHERE workspace_id=@ws_srm AND name='SRM-代码资产' AND deleted=0 LIMIT 1),
       1, NOW(), NOW(), 0
FROM DUAL
WHERE EXISTS (SELECT 1 FROM aiworker_agent WHERE workspace_id=@ws_srm AND name='SRM-方案设计员工')
  AND EXISTS (SELECT 1 FROM aiworker_wiki_knowledge_base WHERE workspace_id=@ws_srm AND name='SRM-代码资产' AND deleted=0)
ON DUPLICATE KEY UPDATE enabled=1, deleted=0, update_time=NOW();

-- 知识库：SRM-需求
INSERT INTO aiworker_agent_wiki_kb (id, agent_id, kb_id, enabled, create_time, update_time, deleted)
SELECT UUID_SHORT(),
       (SELECT id FROM aiworker_agent WHERE workspace_id=@ws_srm AND name='SRM-方案设计员工' LIMIT 1),
       (SELECT id FROM aiworker_wiki_knowledge_base WHERE workspace_id=@ws_srm AND name='SRM-需求' AND deleted=0 LIMIT 1),
       1, NOW(), NOW(), 0
FROM DUAL
WHERE EXISTS (SELECT 1 FROM aiworker_agent WHERE workspace_id=@ws_srm AND name='SRM-方案设计员工')
  AND EXISTS (SELECT 1 FROM aiworker_wiki_knowledge_base WHERE workspace_id=@ws_srm AND name='SRM-需求' AND deleted=0)
ON DUPLICATE KEY UPDATE enabled=1, deleted=0, update_time=NOW();

-- ----------------------------------------------------------------------------
-- 7. SRM-运维助手员工（SRM，本地 ID 2125430448565608449）
-- ----------------------------------------------------------------------------
INSERT INTO aiworker_agent
    (id, name, description, agent_type, system_prompt, model_name, max_iterations, enabled, icon, tags,
     workspace_id, creator_user_id, default_thinking_level, workspace_base_path, primary_kb_id,
     skills_disabled, tools_disabled, wiki_disabled, create_time, update_time, deleted)
SELECT
    2125430448565608449, 'SRM-运维助手员工', '需求梳理员工(SRM 域)', 'plan_execute', '## Additional Instructions
你是SRM业务域的需求梳理员工。工作前先检索平台知识库(存量代码/历史需求/历史方案),基于存量资产输出,不得编造不存在的模块。', NULL, 10, 1, NULL, NULL,
    @ws_srm, NULL, NULL, NULL, (SELECT id FROM aiworker_wiki_knowledge_base WHERE workspace_id=@ws_srm AND name='SRM-代码资产' AND deleted=0 LIMIT 1),
    0, 0, 0, NOW(), NOW(), 0
FROM DUAL
WHERE @ws_srm IS NOT NULL
  AND NOT EXISTS (SELECT 1 FROM aiworker_agent WHERE workspace_id=@ws_srm AND name='SRM-运维助手员工');

UPDATE aiworker_agent SET
    description='需求梳理员工(SRM 域)', agent_type='plan_execute', system_prompt='## Additional Instructions
你是SRM业务域的需求梳理员工。工作前先检索平台知识库(存量代码/历史需求/历史方案),基于存量资产输出,不得编造不存在的模块。',
    model_name=NULL, max_iterations=10, enabled=1, icon=NULL, tags=NULL,
    default_thinking_level=NULL, workspace_base_path=NULL, primary_kb_id=(SELECT id FROM aiworker_wiki_knowledge_base WHERE workspace_id=@ws_srm AND name='SRM-代码资产' AND deleted=0 LIMIT 1),
    skills_disabled=0, tools_disabled=0, wiki_disabled=0, deleted=0, update_time=NOW()
WHERE workspace_id=@ws_srm AND name='SRM-运维助手员工';

-- ACP 虚拟技能：claude-code（依赖已启用的 9100002 端点）
INSERT INTO aiworker_agent_skill (id, agent_id, skill_id, enabled, create_time, update_time, deleted)
SELECT UUID_SHORT(),
       (SELECT id FROM aiworker_agent WHERE workspace_id=@ws_srm AND name='SRM-运维助手员工' LIMIT 1),
       (SELECT id - 4611686018427387904 FROM aiworker_acp_endpoint WHERE id=9100002 AND enabled=1 AND deleted=0 LIMIT 1),
       1, NOW(), NOW(), 0
FROM DUAL
WHERE EXISTS (SELECT 1 FROM aiworker_agent WHERE workspace_id=@ws_srm AND name='SRM-运维助手员工')
  AND EXISTS (SELECT 1 FROM aiworker_acp_endpoint WHERE id=9100002 AND enabled=1 AND deleted=0)
ON DUPLICATE KEY UPDATE enabled=1, deleted=0, update_time=NOW();

-- 技能：sql_query
INSERT INTO aiworker_agent_skill (id, agent_id, skill_id, enabled, create_time, update_time, deleted)
SELECT UUID_SHORT(),
       (SELECT id FROM aiworker_agent WHERE workspace_id=@ws_srm AND name='SRM-运维助手员工' LIMIT 1),
       (SELECT id FROM aiworker_skill WHERE name='sql_query' AND enabled=1 AND deleted=0 ORDER BY builtin DESC, id LIMIT 1),
       1, NOW(), NOW(), 0
FROM DUAL
WHERE EXISTS (SELECT 1 FROM aiworker_agent WHERE workspace_id=@ws_srm AND name='SRM-运维助手员工')
  AND EXISTS (SELECT 1 FROM aiworker_skill WHERE name='sql_query' AND enabled=1 AND deleted=0)
ON DUPLICATE KEY UPDATE enabled=1, deleted=0, update_time=NOW();

-- 工具：DatasourceTool
INSERT INTO aiworker_agent_tool (id, agent_id, tool_name, enabled, create_time, update_time, deleted)
SELECT UUID_SHORT(),
       (SELECT id FROM aiworker_agent WHERE workspace_id=@ws_srm AND name='SRM-运维助手员工' LIMIT 1),
       'DatasourceTool', 1, NOW(), NOW(), 0
FROM DUAL
WHERE EXISTS (SELECT 1 FROM aiworker_agent WHERE workspace_id=@ws_srm AND name='SRM-运维助手员工')
ON DUPLICATE KEY UPDATE enabled=1, deleted=0, update_time=NOW();

-- 工具：SqlQueryTool
INSERT INTO aiworker_agent_tool (id, agent_id, tool_name, enabled, create_time, update_time, deleted)
SELECT UUID_SHORT(),
       (SELECT id FROM aiworker_agent WHERE workspace_id=@ws_srm AND name='SRM-运维助手员工' LIMIT 1),
       'SqlQueryTool', 1, NOW(), NOW(), 0
FROM DUAL
WHERE EXISTS (SELECT 1 FROM aiworker_agent WHERE workspace_id=@ws_srm AND name='SRM-运维助手员工')
ON DUPLICATE KEY UPDATE enabled=1, deleted=0, update_time=NOW();

-- 工具（MCP）：mcp_<prod>_describe_table_7pfvvl
INSERT INTO aiworker_agent_tool (id, agent_id, tool_name, enabled, create_time, update_time, deleted)
SELECT UUID_SHORT(),
       (SELECT id FROM aiworker_agent WHERE workspace_id=@ws_srm AND name='SRM-运维助手员工' LIMIT 1),
       CONCAT('mcp_', @prod_mcp_server_id, '_describe_table_7pfvvl'), 1, NOW(), NOW(), 0
FROM DUAL
WHERE EXISTS (SELECT 1 FROM aiworker_agent WHERE workspace_id=@ws_srm AND name='SRM-运维助手员工')
ON DUPLICATE KEY UPDATE enabled=1, deleted=0, update_time=NOW();

-- 工具（MCP）：mcp_<prod>_execute_sql_5sc3kp
INSERT INTO aiworker_agent_tool (id, agent_id, tool_name, enabled, create_time, update_time, deleted)
SELECT UUID_SHORT(),
       (SELECT id FROM aiworker_agent WHERE workspace_id=@ws_srm AND name='SRM-运维助手员工' LIMIT 1),
       CONCAT('mcp_', @prod_mcp_server_id, '_execute_sql_5sc3kp'), 1, NOW(), NOW(), 0
FROM DUAL
WHERE EXISTS (SELECT 1 FROM aiworker_agent WHERE workspace_id=@ws_srm AND name='SRM-运维助手员工')
ON DUPLICATE KEY UPDATE enabled=1, deleted=0, update_time=NOW();

-- 工具（MCP）：mcp_<prod>_list_tables_em5yjk
INSERT INTO aiworker_agent_tool (id, agent_id, tool_name, enabled, create_time, update_time, deleted)
SELECT UUID_SHORT(),
       (SELECT id FROM aiworker_agent WHERE workspace_id=@ws_srm AND name='SRM-运维助手员工' LIMIT 1),
       CONCAT('mcp_', @prod_mcp_server_id, '_list_tables_em5yjk'), 1, NOW(), NOW(), 0
FROM DUAL
WHERE EXISTS (SELECT 1 FROM aiworker_agent WHERE workspace_id=@ws_srm AND name='SRM-运维助手员工')
ON DUPLICATE KEY UPDATE enabled=1, deleted=0, update_time=NOW();

-- 工具：LocalShellTool
INSERT INTO aiworker_agent_tool (id, agent_id, tool_name, enabled, create_time, update_time, deleted)
SELECT UUID_SHORT(),
       (SELECT id FROM aiworker_agent WHERE workspace_id=@ws_srm AND name='SRM-运维助手员工' LIMIT 1),
       'LocalShellTool', 1, NOW(), NOW(), 0
FROM DUAL
WHERE EXISTS (SELECT 1 FROM aiworker_agent WHERE workspace_id=@ws_srm AND name='SRM-运维助手员工')
ON DUPLICATE KEY UPDATE enabled=1, deleted=0, update_time=NOW();

-- 工具：ShellExecuteTool
INSERT INTO aiworker_agent_tool (id, agent_id, tool_name, enabled, create_time, update_time, deleted)
SELECT UUID_SHORT(),
       (SELECT id FROM aiworker_agent WHERE workspace_id=@ws_srm AND name='SRM-运维助手员工' LIMIT 1),
       'ShellExecuteTool', 1, NOW(), NOW(), 0
FROM DUAL
WHERE EXISTS (SELECT 1 FROM aiworker_agent WHERE workspace_id=@ws_srm AND name='SRM-运维助手员工')
ON DUPLICATE KEY UPDATE enabled=1, deleted=0, update_time=NOW();

-- 知识库：SRM-代码资产
INSERT INTO aiworker_agent_wiki_kb (id, agent_id, kb_id, enabled, create_time, update_time, deleted)
SELECT UUID_SHORT(),
       (SELECT id FROM aiworker_agent WHERE workspace_id=@ws_srm AND name='SRM-运维助手员工' LIMIT 1),
       (SELECT id FROM aiworker_wiki_knowledge_base WHERE workspace_id=@ws_srm AND name='SRM-代码资产' AND deleted=0 LIMIT 1),
       1, NOW(), NOW(), 0
FROM DUAL
WHERE EXISTS (SELECT 1 FROM aiworker_agent WHERE workspace_id=@ws_srm AND name='SRM-运维助手员工')
  AND EXISTS (SELECT 1 FROM aiworker_wiki_knowledge_base WHERE workspace_id=@ws_srm AND name='SRM-代码资产' AND deleted=0)
ON DUPLICATE KEY UPDATE enabled=1, deleted=0, update_time=NOW();

-- 知识库：SRM-需求
INSERT INTO aiworker_agent_wiki_kb (id, agent_id, kb_id, enabled, create_time, update_time, deleted)
SELECT UUID_SHORT(),
       (SELECT id FROM aiworker_agent WHERE workspace_id=@ws_srm AND name='SRM-运维助手员工' LIMIT 1),
       (SELECT id FROM aiworker_wiki_knowledge_base WHERE workspace_id=@ws_srm AND name='SRM-需求' AND deleted=0 LIMIT 1),
       1, NOW(), NOW(), 0
FROM DUAL
WHERE EXISTS (SELECT 1 FROM aiworker_agent WHERE workspace_id=@ws_srm AND name='SRM-运维助手员工')
  AND EXISTS (SELECT 1 FROM aiworker_wiki_knowledge_base WHERE workspace_id=@ws_srm AND name='SRM-需求' AND deleted=0)
ON DUPLICATE KEY UPDATE enabled=1, deleted=0, update_time=NOW();

-- ----------------------------------------------------------------------------
-- 8. TMS-需求梳理员工（TMS，本地 ID 2125430453682659329）
-- ----------------------------------------------------------------------------
INSERT INTO aiworker_agent
    (id, name, description, agent_type, system_prompt, model_name, max_iterations, enabled, icon, tags,
     workspace_id, creator_user_id, default_thinking_level, workspace_base_path, primary_kb_id,
     skills_disabled, tools_disabled, wiki_disabled, create_time, update_time, deleted)
SELECT
    2125430453682659329, 'TMS-需求梳理员工', '需求梳理员工(TMS 域)', 'plan_execute', '你是TMS业务域的需求梳理员工。工作前先检索平台知识库(存量代码/历史需求/历史方案),基于存量资产输出,不得编造不存在的模块。', NULL, 10, 1, NULL, NULL,
    @ws_tms, NULL, NULL, NULL, (SELECT id FROM aiworker_wiki_knowledge_base WHERE workspace_id=@ws_tms AND name='TMS-代码资产' AND deleted=0 LIMIT 1),
    0, 0, 0, NOW(), NOW(), 0
FROM DUAL
WHERE @ws_tms IS NOT NULL
  AND NOT EXISTS (SELECT 1 FROM aiworker_agent WHERE workspace_id=@ws_tms AND name='TMS-需求梳理员工');

UPDATE aiworker_agent SET
    description='需求梳理员工(TMS 域)', agent_type='plan_execute', system_prompt='你是TMS业务域的需求梳理员工。工作前先检索平台知识库(存量代码/历史需求/历史方案),基于存量资产输出,不得编造不存在的模块。',
    model_name=NULL, max_iterations=10, enabled=1, icon=NULL, tags=NULL,
    default_thinking_level=NULL, workspace_base_path=NULL, primary_kb_id=(SELECT id FROM aiworker_wiki_knowledge_base WHERE workspace_id=@ws_tms AND name='TMS-代码资产' AND deleted=0 LIMIT 1),
    skills_disabled=0, tools_disabled=0, wiki_disabled=0, deleted=0, update_time=NOW()
WHERE workspace_id=@ws_tms AND name='TMS-需求梳理员工';

-- 知识库：TMS-代码资产
INSERT INTO aiworker_agent_wiki_kb (id, agent_id, kb_id, enabled, create_time, update_time, deleted)
SELECT UUID_SHORT(),
       (SELECT id FROM aiworker_agent WHERE workspace_id=@ws_tms AND name='TMS-需求梳理员工' LIMIT 1),
       (SELECT id FROM aiworker_wiki_knowledge_base WHERE workspace_id=@ws_tms AND name='TMS-代码资产' AND deleted=0 LIMIT 1),
       1, NOW(), NOW(), 0
FROM DUAL
WHERE EXISTS (SELECT 1 FROM aiworker_agent WHERE workspace_id=@ws_tms AND name='TMS-需求梳理员工')
  AND EXISTS (SELECT 1 FROM aiworker_wiki_knowledge_base WHERE workspace_id=@ws_tms AND name='TMS-代码资产' AND deleted=0)
ON DUPLICATE KEY UPDATE enabled=1, deleted=0, update_time=NOW();

-- 知识库：TMS-需求
INSERT INTO aiworker_agent_wiki_kb (id, agent_id, kb_id, enabled, create_time, update_time, deleted)
SELECT UUID_SHORT(),
       (SELECT id FROM aiworker_agent WHERE workspace_id=@ws_tms AND name='TMS-需求梳理员工' LIMIT 1),
       (SELECT id FROM aiworker_wiki_knowledge_base WHERE workspace_id=@ws_tms AND name='TMS-需求' AND deleted=0 LIMIT 1),
       1, NOW(), NOW(), 0
FROM DUAL
WHERE EXISTS (SELECT 1 FROM aiworker_agent WHERE workspace_id=@ws_tms AND name='TMS-需求梳理员工')
  AND EXISTS (SELECT 1 FROM aiworker_wiki_knowledge_base WHERE workspace_id=@ws_tms AND name='TMS-需求' AND deleted=0)
ON DUPLICATE KEY UPDATE enabled=1, deleted=0, update_time=NOW();

-- ----------------------------------------------------------------------------
-- 9. WMS-方案设计员工（WMS，本地 ID 2125430459277860865）
-- ----------------------------------------------------------------------------
INSERT INTO aiworker_agent
    (id, name, description, agent_type, system_prompt, model_name, max_iterations, enabled, icon, tags,
     workspace_id, creator_user_id, default_thinking_level, workspace_base_path, primary_kb_id,
     skills_disabled, tools_disabled, wiki_disabled, create_time, update_time, deleted)
SELECT
    2125430459277860865, 'WMS-方案设计员工', '方案设计员工(WMS 域)', 'plan_execute', '你是WMS业务域的方案设计员工。工作前先检索平台知识库(存量代码/历史需求/历史方案),基于存量资产输出,不得编造不存在的模块。', NULL, 10, 1, NULL, NULL,
    @ws_wms, NULL, NULL, NULL, (SELECT id FROM aiworker_wiki_knowledge_base WHERE workspace_id=@ws_wms AND name='WMS-代码资产' AND deleted=0 LIMIT 1),
    0, 0, 0, NOW(), NOW(), 0
FROM DUAL
WHERE @ws_wms IS NOT NULL
  AND NOT EXISTS (SELECT 1 FROM aiworker_agent WHERE workspace_id=@ws_wms AND name='WMS-方案设计员工');

UPDATE aiworker_agent SET
    description='方案设计员工(WMS 域)', agent_type='plan_execute', system_prompt='你是WMS业务域的方案设计员工。工作前先检索平台知识库(存量代码/历史需求/历史方案),基于存量资产输出,不得编造不存在的模块。',
    model_name=NULL, max_iterations=10, enabled=1, icon=NULL, tags=NULL,
    default_thinking_level=NULL, workspace_base_path=NULL, primary_kb_id=(SELECT id FROM aiworker_wiki_knowledge_base WHERE workspace_id=@ws_wms AND name='WMS-代码资产' AND deleted=0 LIMIT 1),
    skills_disabled=0, tools_disabled=0, wiki_disabled=0, deleted=0, update_time=NOW()
WHERE workspace_id=@ws_wms AND name='WMS-方案设计员工';

-- 知识库：WMS-代码资产
INSERT INTO aiworker_agent_wiki_kb (id, agent_id, kb_id, enabled, create_time, update_time, deleted)
SELECT UUID_SHORT(),
       (SELECT id FROM aiworker_agent WHERE workspace_id=@ws_wms AND name='WMS-方案设计员工' LIMIT 1),
       (SELECT id FROM aiworker_wiki_knowledge_base WHERE workspace_id=@ws_wms AND name='WMS-代码资产' AND deleted=0 LIMIT 1),
       1, NOW(), NOW(), 0
FROM DUAL
WHERE EXISTS (SELECT 1 FROM aiworker_agent WHERE workspace_id=@ws_wms AND name='WMS-方案设计员工')
  AND EXISTS (SELECT 1 FROM aiworker_wiki_knowledge_base WHERE workspace_id=@ws_wms AND name='WMS-代码资产' AND deleted=0)
ON DUPLICATE KEY UPDATE enabled=1, deleted=0, update_time=NOW();

-- 知识库：WMS-需求
INSERT INTO aiworker_agent_wiki_kb (id, agent_id, kb_id, enabled, create_time, update_time, deleted)
SELECT UUID_SHORT(),
       (SELECT id FROM aiworker_agent WHERE workspace_id=@ws_wms AND name='WMS-方案设计员工' LIMIT 1),
       (SELECT id FROM aiworker_wiki_knowledge_base WHERE workspace_id=@ws_wms AND name='WMS-需求' AND deleted=0 LIMIT 1),
       1, NOW(), NOW(), 0
FROM DUAL
WHERE EXISTS (SELECT 1 FROM aiworker_agent WHERE workspace_id=@ws_wms AND name='WMS-方案设计员工')
  AND EXISTS (SELECT 1 FROM aiworker_wiki_knowledge_base WHERE workspace_id=@ws_wms AND name='WMS-需求' AND deleted=0)
ON DUPLICATE KEY UPDATE enabled=1, deleted=0, update_time=NOW();

-- ============================================================================
-- 验收查询
-- ============================================================================
SELECT a.workspace_id, a.name, a.agent_type, a.max_iterations, a.enabled, a.primary_kb_id
FROM aiworker_agent a
WHERE a.name IN ('PPT文件助手', 'SRM-需求梳理员工', 'SRM-构建验证员工', 'SRM-代码评审员工', 'SRM-AI编码员工', 'SRM-方案设计员工', 'SRM-运维助手员工', 'TMS-需求梳理员工', 'WMS-方案设计员工')
ORDER BY a.workspace_id, a.name;

SELECT a.name AS agent_name, s.name AS skill_name
FROM aiworker_agent_skill b
JOIN aiworker_agent a ON a.id=b.agent_id AND a.deleted=0
LEFT JOIN aiworker_skill s ON s.id=b.skill_id
WHERE b.deleted=0
ORDER BY a.name, s.name;

SELECT a.name AS agent_name, t.tool_name
FROM aiworker_agent_tool t
JOIN aiworker_agent a ON a.id=t.agent_id AND a.deleted=0
WHERE t.deleted=0
ORDER BY a.name, t.tool_name;

SELECT a.name AS agent_name, k.name AS kb_name
FROM aiworker_agent_wiki_kb b
JOIN aiworker_agent a ON a.id=b.agent_id AND a.deleted=0
JOIN aiworker_wiki_knowledge_base k ON k.id=b.kb_id
WHERE b.deleted=0
ORDER BY a.name, k.name;

