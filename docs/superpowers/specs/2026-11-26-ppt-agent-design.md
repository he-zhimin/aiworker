# PPT 生成 Agent 设计（deck-studio）

**日期：** 2026-11-26
**状态：** 待评审
**关联路线图：** `docs/superpowers/plans/2026-11-26-aiworker-optimization-roadmap.md`（P3 场景兼容的垂直落地样例）

## 1. 背景

现有 PPT 能力只有 `PptxRenderTool` + `MarkdownPptxRenderer`：Markdown 转 PPTX，字号写死（标题 32 / 要点 20 / 正文 18），无母版、无主题、无版式，图片最多每页 3 张。产出的文件“能打开”，但达不到对外交付的排版水准。

用户提供了一份可参考的成品模板（58 页、16:9、稳重蓝配色、OPPOSans 字体），希望新 Agent 产出的 PPT 在版式与图文关系上接近该水准，且**成品必须可编辑**（不是图片拼贴）。

## 2. 目标与非目标

### 目标

- 对话内一句话出成品：场景 + 页数 + 主题 → `.pptx` 下载链接。
- 版式来自经人工策展的模板原型页，而不是运行时拼坐标，保证稳定与美观。
- 页数可由用户指定，也可按场景默认；构建后强制校验页数。
- 图片优先免版权图库，失败转 AI 生图，再失败用模板装饰占位，不留空槽。
- 成品可编辑：文字是文本框、图表是原生图表、图片是独立图片对象。
- 成品 ≤20MB（`send_file` 上限），10–15 页典型耗时 ≤60s。

### 非目标

- 不做 HTML → PPTX 截图式转换（不可编辑，且需要浏览器渲染栈）。
- 不引入 pptxgenjs / LibreOffice 作为硬依赖；预览器按环境探测。
- 不改造现有 `PptxRenderTool`（保留为极简降级路径）。
- 不做多租户、不做在线协同编辑、不做 PPT 模板市场。
- 不在代码里播种固定员工；演示员工只进 `db/data-*.sql`。

## 3. 关键决策

| 决策 | 选择 | 理由 |
|---|---|---|
| 形态 | **Skill（技能包）+ 独立数字员工** | 需要 prompt 方法论 + 脚本 + 模板资产 + 工具编排；单个 Tool 装不下 |
| 渲染 | **Python + python-pptx 克隆原型页** | 可编辑、可控版式、脚本化稳定；POI 重建成本高且难保美观 |
| 版式来源 | **从参考模板策展 16 个原型页** | 保留人工设计的配色/字号/间距，避免运行时重造设计系统 |
| 模型职责 | **只产出 `deck.json`，不碰坐标字号** | 把“内容”和“排版”解耦，是稳定性的根 |
| 页数 | **规划期预算 + 构建期校验** | 用户可指定；避免截断导致结构残缺或注水凑页 |
| 预览 | PowerPoint COM 优先，LibreOffice 兜底，都无则跳过 | Windows 部署已有 Office；不新增系统依赖 |
| 图片搜索 | 新增 `image_search` 工具（Pexels/Unsplash） | 现有 `web_search` 不返回图片 |
| 交付 | 复用 `send_file` + `GeneratedFileCache` | 已有 7 天缓存、IM 附件、下载链接 |

## 4. 架构

```
用户消息（场景 / 页数 / 主题）
        │
        ▼
数字员工「PPT 设计师」（system prompt 固定工作流）
        │  load_skill("deck-studio")
        ▼
deck-studio SKILL.md（方法论：选型、页数预算、容量、文案规则）
        │  产出 deck.json（模型唯一产物）
        ▼
deck_build 工具（skill script → scripts/build_deck.py）
        │  读 templates/template-sm.pptx + references/layouts.json
        │  克隆原型页 → 填文字 / 图片 / 图表数据 → 压缩图片
        ▼
out/<slug>.pptx（≤20MB）
        │
        ├─ deck_preview（可选）→ PNG → image_analyze 逐页评分 → 最多重排 2 轮
        └─ send_file → /api/v1/files/generated/{uuid}
```

### 组件与职责

| 组件 | 位置 | 职责 | 依赖 |
|---|---|---|---|
| `deck-studio` 技能 | `aiworker-server/src/main/resources/skills/deck-studio/` | 方法论、参数、自检清单、脚本入口声明 | 无 |
| `build_deck.py` | 同上 `scripts/` | `deck.json` → pptx；页数与槽位校验；图片裁切压缩 | python-pptx、Pillow |
| `preview.py` | 同上 `scripts/` | pptx → PNG 目录；COM/LibreOffice 探测 | PowerPoint 或 LibreOffice（可选） |
| `template-sm.pptx` | 同上 `templates/` | 16 个原型页的精简模板（目标 <8MB） | — |
| `layouts.json` | 同上 `references/` | 原型槽位定义（shape id、字数上限、图片/图表槽） | — |
| `image_search` 工具 | `tool/builtin/ImageSearchTool.java`（新增） | 关键词+构图搜索、下载、缓存、署名 | Pexels/Unsplash API key |
| 既有工具 | — | `image_generate`、`image_analyze`、`web_search`、`send_file`、`skill_script` | — |
| 数字员工 | 数据（UI 创建或 `db/data-*.sql`） | 固定 system prompt 与技能/工具绑定 | 上述能力 |

## 5. 数据契约

### 5.1 `deck.json`（模型产出，可读可改）

```json
{
  "meta": {
    "title": "Q4 运营汇报",
    "scenario": "report",
    "pageTarget": 10,
    "language": "zh",
    "author": "运营中心",
    "date": "2026-11"
  },
  "slides": [
    { "archetype": "cover", "title": "Q4 运营汇报", "subtitle": "2026 · 运营中心" },
    { "archetype": "toc", "title": "目录", "items": ["业绩概览", "关键动作", "问题与计划"] },
    { "archetype": "section", "title": "01", "subtitle": "业绩概览" },
    { "archetype": "bullets", "title": "三项关键动作", "bullets": ["…", "…", "…"] },
    { "archetype": "chart-single", "title": "月活连续三月增长",
      "chart": { "type": "line", "categories": ["8月","9月","10月"],
                 "series": [{ "name": "MAU（万）", "values": [12.4, 14.1, 16.8] }],
                 "unit": "万" } },
    { "archetype": "ending", "title": "谢谢", "subtitle": "Q & A" }
  ]
}
```

字段规则：

- `archetype` 必填，必须属于 `layouts.json` 注册的原型。
- 文本槽按 `layouts.json` 的 `maxChars` 截断并计数；超限由构建脚本报错并指出页码与槽位。
- `pageTarget` 必填（由规划阶段写入），构建脚本校验 `slides.length == pageTarget`。
- 图片槽为 `image`（本地路径或 URL）；`credit` 可选，写入该页备注。
- 图表槽为 `chart`：`type ∈ {line, bar, column, pie, doughnut}`；`series[].values` 长度必须等于 `categories` 长度。
- 允许 `notes`：写入演讲者备注。

### 5.2 `layouts.json`（模板槽位映射，人工维护一次）

```json
{
  "cover": {
    "slideIndex": 2,
    "slots": {
      "title":    { "shapeId": "s3",  "maxChars": 24, "required": true },
      "subtitle": { "shapeId": "s5",  "maxChars": 40 },
      "image":    { "kind": "picture", "index": 0, "aspect": "16:9", "optional": true }
    }
  },
  "chart-single": {
    "slideIndex": 30,
    "slots": {
      "title": { "shapeId": "s4", "maxChars": 28, "required": true },
      "chart": { "kind": "chart", "index": 0, "maxSeries": 3, "maxCategories": 8 }
    }
  }
}
```

- `slideIndex` 指向 `template-sm.pptx` 中的原型页（0-based）。
- 文本槽优先按 `shapeId` 定位，回退按 `name`，再回退按占位文本匹配；三者都失败则构建失败，不静默跳过。
- 图片槽按图片序号定位；图表槽按 chart 序号定位，使用 `chart.replace_data()` 保图表类型与样式。
- 模板页只读：构建时深拷贝到输出文件，永不修改 `template-sm.pptx`。

## 6. 页数预算

### 6.1 输入与默认

| 场景 | 默认页数 | 允许范围 |
|---|---|---|
| `report`（工作汇报/总结） | 10 | 6–20 |
| `proposal`（方案/路演/提案） | 14 | 8–25 |
| `training`（培训/分享） | 18 | 10–30 |
| 未声明场景 | 10 | 6–30 |

- 用户显式给出页数 → 取该值并夹紧到对应范围；夹紧时回复中说明。
- 用户未给 → 用场景默认，并在生成前声明「按 N 页规划」。

### 6.2 固定成本

先扣除结构页，剩余页数按章节权重分配：

| 结构项 | 页数 |
|---|---|
| 封面 | 1 |
| 致谢/结束 | 1 |
| 目录（章节数 > 1） | 1 |
| 章节过渡（每个一级章节） | 1 |

示例：目标 10 页、3 个章节 → 固定 1+1+1+3=6，剩 4 页给正文内容。

### 6.3 容量与分配

- 每个原型声明容量：`bullets` ≤5 条（每条 ≤40 字）、`two-column` 每列 ≤4 条、`chart-single` 1 图、`chart-multi` 2–3 图、`text-image` 正文 ≤80 字。
- 章节权重按内容要点数分配，最少 1 页；余数按权重从大到小补。
- 单章节正文页 > 4 时，规划器必须拆成 2–3 个不同原型（如要点 → 图表 → 案例），避免连续同构页。

### 6.4 两种失衡

| 情况 | 处理 |
|---|---|
| 内容量 > 页数预算 | 合并同类要点、把细节降级为演讲备注；不允许把 8 条塞进 5 条容量的页面。回复中说明「已压缩 X 处」 |
| 页数预算 > 内容量 | 不注水。优先补**附录页**（数据明细、对比表、Q&A、备选方案），并在页脚标注「附录」；仍不足则如实说明实际页数并请用户确认 |

### 6.5 校验

构建脚本在写文件前执行，任一失败即退出并返回结构化错误（页码 + 槽位 + 原因）：

- `slides.length == pageTarget`
- 每个 `required` 槽位非空
- 文本长度 ≤ `maxChars`
- 图片文件存在且可解码
- 图表数据长度一致
- 估算文件大小 ≤20MB（超限先降采样，仍超则失败）

## 7. 图片流程

1. `image_search(query, orientation, count)`：
   - Pexels 优先，Unsplash 兜底；key 从技能密钥仓或 `AIWORKER_IMAGE_SEARCH_*` 读取。
   - 下载到 `workspace/assets/images/<sha1>.<ext>`，按 `query+orientation+provider` 缓存，命中不重复请求。
   - 返回 `{path, width, height, author, sourceUrl, license}`；署名写入该页备注。
2. 搜索无结果 / 无 key → `image_generate`，按槽位比例传 `size`（16:9 用 `1792x1024`，竖版用 `1024x1792`）。
3. 生图失败 → 用模板内置装饰形状 + 纯色块占位，页脚标注「示意图」。
4. 所有图片在构建时按槽位裁切（cover）并压缩到长边 ≤1600px、JPEG q82；透明 PNG 保留 PNG。

## 8. 脚本接口

**前置改动：** `runSkillScript` 当前硬编码 30s 超时（`SkillScriptTool` 调用无参重载）。为其增加可选 `timeoutSeconds` 参数（夹紧 1–600，默认 30），透传给已有的 `SkillScriptExecutionService.execute(..., timeoutSeconds)` 重载。没有这一项，预览脚本在 PowerPoint COM 冷启动时必然超时。

脚本统一通过 `runSkillScript(skillName="deck-studio", scriptPath="scripts/...", args=<JSON>)` 调用，不用 `scripts:` 类型化包装（避免额外工具注册与绑定步骤）。

### `build_deck.py`

参数：`{"deckPath": "out/q4/deck.json", "outPath": "out/q4/q4.pptx", "timeoutSeconds": 60}`

- 退出码 0 时 stdout 输出 JSON：`{ "path": "...", "pages": 10, "bytes": 1234567, "warnings": [] }`
- 非 0 时 stdout 输出 `{ "error": "...", "page": 4, "slot": "bullets", "detail": "..." }`
- 目标耗时：10–15 页 <30s；超过则提示减少图片数或先跑 `--validate`。

### `preview.py`

参数：`{"pptxPath": "out/q4/q4.pptx", "outDir": "out/q4/preview", "pages": "1-8", "timeoutSeconds": 180}`

- 探测顺序：PowerPoint COM → LibreOffice `soffice` → 退出码 3（无预览能力）。
- 输出 PNG 列表 JSON；单页 1280×720。
- 页数多时按 6–8 页一批调用，避免单次过长。

## 9. 技能定义

`SKILL.md` 关键内容：

- `name: deck-studio`、`type: builtin`
- `dependencies.tools`（`SkillDependencyChecker` 同时接受 `@Tool` 函数名与 bean 名）：

```yaml
dependencies:
  commands: [python]
  tools:
    - runSkillScript
    - send_file
    - image_generate
    - image_analyze
    - web_search
    # image_search 在 M4 工具落地后才加入；提前声明会让技能安装即报缺依赖
```
- 正文固定工作流：
  1. 识别场景、受众、页数（未给则用默认并声明）
  2. 先出大纲（章节 + 每章页数 + 原型），**用户未要求直接生成时先确认大纲**
  3. 收集素材（`web_search` / 用户提供的数据），确定图表数据
  4. 图片：逐槽 `image_search` → `image_generate`
  5. 生成 `deck.json` 到 `out/<slug>/deck.json`
  6. 调 `deck_build`；失败按错误定位修 `deck.json` 重试，最多 3 次
  7. （可选）`deck_preview` + `image_analyze` 逐页检查：溢出、空槽、图文不符；最多重排 2 轮
  8. `send_file` 交付，并汇报页数、图表数、图片署名
- 文案规则：标题 ≤20 字、要点 ≤40 字、一页一个论点、禁止整段粘贴。
- 页数规则：引用第 6 节，禁止为凑页拆句。

## 10. 员工配置

推荐新建独立员工「PPT 设计师」：

- 类型：`react`（技能正文已给出步骤，无需 Plan-Execute）
- 系统提示：擅长商务演示设计；先确认场景与页数；不编造数据，缺数据时要求用户提供或标注「示意」。
- 绑定技能：`deck-studio`
- 绑定工具（按运行时函数名）：`runSkillScript`、`send_file`、`web_search`、`image_generate`、`image_analyze`；M4 起追加 `image_search`
- 知识库：可选（品牌规范 / 历史 PPT 文案）

注意：技能的 `dependencies.tools` 只做注册表检查；员工没有勾选的工具，模型运行时看不到。绑定清单以本节为准，技能安装成功不代表员工可用。

不在代码里创建该员工。需要演示数据时加入 `db/data-*.sql`，由用户决定是否随部署分发。

## 11. 失败与降级

| 失败点 | 行为 |
|---|---|
| python / python-pptx 缺失 | 技能 preflight 报错，给出安装命令；不生成半成品 |
| 模板或 `layouts.json` 缺失 | 构建失败并提示重装技能；降级到 `PptxRenderTool` 需用户显式同意 |
| 字体缺失（OPPOSans） | 构建时统一替换为 `Microsoft YaHei` 并 WARN；预览与成品一致 |
| 无 COM / LibreOffice | 跳过预览，仅做结构校验；回复中说明「未做视觉质检」 |
| 图片搜索无 key | 直接走 AI 生图，回复中提示可配置图库 key |
| 成品 >20MB | 图片二次压缩（长边 1200px、q75）；仍超则删减非关键图片并说明 |
| 构建超时 | 拆分：先 `deck_build --validate`，再正式构建；仍超时则减少页数或图片数 |

## 12. 测试

### Python 单测（skill 内）

- 给定样例 `deck.json` 构建后重新打开：页数、每页文本、图片数、图表 series 与输入一致。
- 页数不匹配、槽位超长、图片缺失、图表长度不一致 → 分别断言结构化错误。
- 图表数据替换后图表类型与系列名保持。
- 图片压缩后长边 ≤1600px，文件总大小下降。

### Java 单测

- `SkillScriptTool`：`timeoutSeconds` 透传、缺省 30s、超 600 夹紧、非法值回退默认。
- `ImageSearchTool`：mock HTTP 返回结果、缓存命中、无 key 报错文案（含变量名）、下载失败降级。
- `SkillScriptExecutionService` 已覆盖脚本超时与 pip 镜像，无需改动。

### 端到端

- 聊天输入「做一份 10 页的 Q4 运营汇报，主题稳重蓝」→ 产出 pptx，页数=10，无空槽，可被 python-pptx 打开，≤20MB。
- 三个场景 fixture（report / proposal / training）各跑一次，断言结构页齐全、章节页数与大纲一致。
- 指定 6 页（低于默认）与 25 页（高于默认）各一次，断言夹紧提示与页数一致。

## 13. 实施阶段

| 阶段 | 范围 | 退出标准 |
|---|---|---|
| M1 骨架 | `runSkillScript` 增加 `timeoutSeconds`；6 原型（cover / toc / section / bullets / chart-single / ending）、`deck.json`、`layouts.json`、`build_deck.py`、页数与槽位校验 | 对话产出 10 页汇报，结构校验通过 |
| M2 全量版式 | 补齐其余 10 个原型（big-number / two-column / text-image / full-bleed / timeline / matrix / chart-multi / quote / comparison-table / appendix）、图片槽与裁切 | 三个场景 fixture 全绿 |
| M3 视觉质检 | `preview.py` + `image_analyze` 评分与重排、字体回退 | 预览可用环境下自动发现并修复 ≥1 类溢出 |
| M4 图库 | `image_search` 工具 + 缓存 + 署名 + key 配置 | 无 key 时正常降级；有 key 时搜图命中 |

## 14. 风险

| 风险 | 缓解 |
|---|---|
| 模板 shape id 不稳定（重新策展后错位） | `layouts.json` 与模板同版本发布；构建前做槽位自检 |
| 克隆页携带多余依赖（母版、备注、隐藏页） | 精简模板时清理未用版式与媒体；构建只拷贝目标页 |
| 中文字体授权 / 缺失 | 不内嵌字体；缺失时回退微软雅黑并提示 |
| 图表替换破坏样式 | 只替换数据，不重建 chart；样例单测覆盖 |
| 员工绑定遗漏工具 | 技能 `tools:` 契约 + 首次调用早失败 + 员工配置检查清单 |
| 大页数构建超时 | 分批构建、压缩图片、限制单页图片数 |

## 15. 验收标准

1. 技能出现在技能市场，安装/启用后可在员工技能 tab 勾选。
2. 员工勾选技能与所需工具（M1–M3 不含 `image_search`）后，一句话产出可下载 pptx。
3. 用户指定页数时，成品页数与目标一致；未指定时按场景默认并声明。
4. 成品在 PowerPoint 中可直接编辑文字、图表、图片。
5. 页数不匹配、槽位超长、图片缺失时，错误信息包含页码与槽位，不产出损坏文件。
6. 无 python-pptx 环境时给出可执行的修复提示，不静默失败。