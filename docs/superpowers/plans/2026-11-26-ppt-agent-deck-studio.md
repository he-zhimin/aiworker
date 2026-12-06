# PPT Agent (deck-studio) Implementation Plan — M1

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Ship a `deck-studio` skill that turns structured JSON into an editable, professionally laid-out `.pptx` by cloning curated pages from the 稳重蓝 template, plus a preview/QA loop.

**Architecture:** The model only produces `deck.json`. Python fills text, charts, and images into pre-designed prototype pages copied from a slimmed 31-slide template, then deletes unused prototypes so the output page count is exact. PowerPoint COM exports PNG previews for inspection. No HTML screenshots; every title/body/chart/image stays natively editable.

**Tech Stack:** Python 3.13, python-pptx 1.0.2, Pillow 12.2, PowerPoint COM 16.0 (preview), Java 21 / Spring Boot (timeout wiring), bundled skill resources.

**Spec:** `docs/superpowers/specs/2026-11-26-ppt-agent-design.md`

**M1 scope:** 7 archetypes (cover / toc / section / points4 / themes4 / chart / ending). Remaining archetypes and image search/generation are M2/M4; M1 uses the template photographs. Runtime vision QA is deferred because `image_analyze` cannot read server-side preview files; M1 uses deterministic build checks plus developer-side PNG inspection.

## Global Constraints

- Do **not** `git commit`, `git push`, or rewrite history. Leave all changes in the working tree; staging happens only on explicit request.
- The product is called **AIWorker** only; do not reintroduce 「太一」.
- Do not seed employees or hardcode any employee/role roster. The PPT 设计师 employee is created by the user in the UI.
- Output `.pptx` must stay ≤ 20 MB (`send_file` limit) and must open in PowerPoint with editable text, charts, and pictures.
- The deck page count must equal `meta.pageTarget` after clamping to 6–30.
- Every template placeholder that would look wrong in a real deck (`Lorem ipsum`, `汇报人：xxx`, `项目A销量`, `LOGO`, …) must be replaced or cleared and then asserted absent.
- `runSkillScript` keeps its 30 s default; the new override is clamped to 1–600 s.
- Preview requires Windows + PowerPoint. Preview failure must never block delivering the `.pptx`.
- Runtime visual QA through `image_analyze` is **not** available for generated PNGs (that tool only reads images uploaded into the conversation). M1 verifies programmatically; dev-side visual inspection uses the exported PNGs. Real runtime vision is M3 work.

---

## File Structure

- Create `logs/make_deck_template.py` — dev-only: delete 51 unused slides, keep 7 prototypes, save `template-sm.pptx`.
- Create `logs/duplicate_template.ps1` — dev-only: PowerPoint COM duplication of content prototypes (31 slides total).
- Create `aiworker-server/src/main/resources/skills/deck-studio/templates/template-sm.pptx` — curated template pool.
- Create `aiworker-server/src/main/resources/skills/deck-studio/references/layouts.json` — archetype → slide indices + shape IDs.
- Create `aiworker-server/src/main/resources/skills/deck-studio/scripts/build_deck.py` — deck renderer.
- Create `aiworker-server/src/main/resources/skills/deck-studio/scripts/preview.py` — PNG export + contact sheets.
- Create `aiworker-server/src/main/resources/skills/deck-studio/scripts/export_png.ps1` — COM export helper.
- Create `aiworker-server/src/main/resources/skills/deck-studio/examples/report.json` — 10-page reference deck.
- Create `aiworker-server/src/main/resources/skills/deck-studio/tests/test_build_deck.py` — renderer tests.
- Create `aiworker-server/src/main/resources/skills/deck-studio/SKILL.md` — agent instructions.
- Modify `aiworker-server/src/main/java/com/aiworker/skill/runtime/SkillScriptExecutionService.java` — clamped timeout overload.
- Modify `aiworker-server/src/main/java/com/aiworker/tool/builtin/SkillScriptTool.java` — expose `timeoutSeconds`.
- Create `aiworker-server/src/test/java/com/aiworker/skill/runtime/SkillScriptExecutionServiceTimeoutTest.java`.

Archetype pool (post-dup indices):

| Archetype | Slides | Capacity |
|---|---|---|
| cover | 1 | 1 page |
| toc | 2 | 1 page |
| points4 | 3–10 | 4 points/page, 8 pages |
| themes4 | 11–16 | 4 photo cards/page, 6 pages |
| section | 17–24 | 8 pages |
| chart | 25–30 | 1 chart + 5 KPIs/page, 6 pages |
| ending | 31 | 1 page |

---

### Task 1: Build the slim 31-slide template and layouts map

**Files:**
- Create: `logs/make_deck_template.py`
- Create: `logs/duplicate_template.ps1`
- Create: `aiworker-server/src/main/resources/skills/deck-studio/templates/template-sm.pptx`
- Create: `aiworker-server/src/main/resources/skills/deck-studio/references/layouts.json`

**Interfaces:**
- Produces: `template-sm.pptx` with the exact 31-slide order above; shape IDs unchanged from the source; `layouts.json` consumed by `build_deck.py`.

- [ ] **Step 1: Write the 7-slide extractor**

```python
# logs/make_deck_template.py
"""Extract the 7 base prototype pages (drops unused media)."""
from pathlib import Path
from pptx import Presentation

SRC = Path("docs/02-稳重蓝配色.pptx")
DST = Path("aiworker-server/src/main/resources/skills/deck-studio/templates/template-sm.pptx")

KEEP = {2, 12, 13, 14, 17, 40, 54}  # 0-based: cover, toc, points4, themes4, section, chart, ending

def main() -> None:
    prs = Presentation(str(SRC))
    lst = prs.slides._sldIdLst
    for idx, sld_id in enumerate(list(lst)):
        if idx not in KEEP:
            prs.part.drop_rel(sld_id.rId)
            lst.remove(sld_id)
    assert len(prs.slides) == 7, len(prs.slides)
    DST.parent.mkdir(parents=True, exist_ok=True)
    prs.save(str(DST))
    print(f"saved={DST} slides={len(prs.slides)} MB={DST.stat().st_size / 1048576:.2f}")

if __name__ == "__main__":
    main()
```

- [ ] **Step 2: Run it and confirm seven slides**

Run: `python logs/make_deck_template.py`
Expected: `saved=... slides=7 MB=7.04` (size within ±1 MB).

- [ ] **Step 3: Write the COM duplication script**

```powershell
# logs/duplicate_template.ps1
param(
    [string]$Path = "D:\projectFile\myProject\AIWorker\aiworker-server\src\main\resources\skills\deck-studio\templates\template-sm.pptx"
)
$ErrorActionPreference = "Stop"
$app = $null
$pres = $null
try {
    $app = New-Object -ComObject PowerPoint.Application
    $pres = $app.Presentations.Open($Path, $false, $false, $false)
    if ($pres.Slides.Count -ne 7) { throw "expected 7 slides, got $($pres.Slides.Count)" }

    # points4 (index 3): 7 duplicates -> 8 pages
    for ($i = 0; $i -lt 7; $i++) { $pres.Slides.Item(3).Duplicate() | Out-Null }
    # themes4 (now index 11): 5 duplicates -> 6 pages
    for ($i = 0; $i -lt 5; $i++) { $pres.Slides.Item(11).Duplicate() | Out-Null }
    # section (now index 17): 7 duplicates -> 8 pages
    for ($i = 0; $i -lt 7; $i++) { $pres.Slides.Item(17).Duplicate() | Out-Null }
    # chart (now index 25): 5 duplicates -> 6 pages
    for ($i = 0; $i -lt 5; $i++) { $pres.Slides.Item(25).Duplicate() | Out-Null }

    if ($pres.Slides.Count -ne 31) { throw "expected 31 slides, got $($pres.Slides.Count)" }
    $pres.Save()
} finally {
    if ($pres -ne $null) { $pres.Close() }
    if ($app -ne $null) { $app.Quit() }
    [System.Runtime.Interopservices.Marshal]::ReleaseComObject($app) | Out-Null
    [GC]::Collect()
}
Write-Output "duplicated=31"
```

- [ ] **Step 4: Run duplication and verify order**

Run: `powershell -NoProfile -ExecutionPolicy Bypass -File logs/duplicate_template.ps1`
Then:

```bash
python - <<'PY'
from pathlib import Path
from pptx import Presentation
p = Presentation('aiworker-server/src/main/resources/skills/deck-studio/templates/template-sm.pptx')
print('slides', len(p.slides), 'MB', round(Path('aiworker-server/src/main/resources/skills/deck-studio/templates/template-sm.pptx').stat().st_size/1048576, 2))
for i, s in enumerate(p.slides, 1):
    texts = [sh.text_frame.text.replace('\n', ' ')[:10] for sh in s.shapes if sh.has_text_frame and sh.text_frame.text.strip()]
    print(i, len(s.shapes), sum(sh.has_chart for sh in s.shapes), texts[:2])
PY
```

Expected: 31 slides, ≤ 12 MB, slides 3–10 show `工作经验总结`, 11–16 show `工作经验总结` + pictures, 17–24 show `项目经验总结`, 25–30 show `项目进展情况` and 6 charts, 31 shows `感谢聆听`.

- [ ] **Step 5: Write `layouts.json`**

```json
{
  "version": 1,
  "template": "templates/template-sm.pptx",
  "archetypes": {
    "cover": {
      "slides": [1],
      "slots": { "year": 18, "title": 19, "author": 20, "logo": 29, "image": 9 }
    },
    "toc": {
      "slides": [2],
      "slots": {
        "items": [
          { "title": 19, "desc": 20 },
          { "title": 26, "desc": 21 },
          { "title": 28, "desc": 22 },
          { "title": 29, "desc": 25 }
        ]
      }
    },
    "points4": {
      "slides": [3, 4, 5, 6, 7, 8, 9, 10],
      "slots": {
        "header": 3,
        "subheader": 4,
        "items": [
          { "num": 271, "title": 263, "sub": 264 },
          { "num": 284, "title": 265, "sub": 266 },
          { "num": 272, "title": 267, "sub": 268 },
          { "num": 273, "title": 269, "sub": 270 }
        ]
      }
    },
    "themes4": {
      "slides": [11, 12, 13, 14, 15, 16],
      "slots": {
        "header": 285,
        "subheader": 286,
        "items": [
          { "num": 33, "title": 22, "sub": 23, "image": 18 },
          { "num": 36, "title": 25, "sub": 26, "image": 16 },
          { "num": 39, "title": 28, "sub": 29, "image": 17 },
          { "num": 56, "title": 30, "sub": 31, "image": 15 }
        ]
      }
    },
    "section": {
      "slides": [17, 18, 19, 20, 21, 22, 23, 24],
      "slots": { "number": 16, "title": 12, "subtitle": 13 }
    },
    "chart": {
      "slides": [25, 26, 27, 28, 29, 30],
      "slots": {
        "title": 6,
        "chartTitle": 319,
        "chart": 314,
        "kpis": [
          { "value": 297, "label": 296 },
          { "value": 301, "label": 300 },
          { "value": 305, "label": 304 },
          { "value": 309, "label": 308 },
          { "value": 312, "label": 324 }
        ],
        "sparklines": [320, 321, 322, 323, 326]
      },
      "remove": [315, 317, 328, 329]
    },
    "ending": {
      "slides": [31],
      "slots": { "title": 5, "subtitle": 6, "author": 7, "logo": 18 }
    }
  }
}
```

- [ ] **Step 6: Verify the map resolves on real slides**

Run:

```bash
python - <<'PY'
import json
from pathlib import Path
from pptx import Presentation
root = Path('aiworker-server/src/main/resources/skills/deck-studio')
lay = json.loads((root/'references/layouts.json').read_text(encoding='utf-8'))
prs = Presentation(str(root/lay['template']))
def index(slide):
    out = {}
    def walk(shapes):
        for sh in shapes:
            out[sh.shape_id] = sh
            if sh.shape_type == 6:
                walk(sh.shapes)
    walk(slide.shapes)
    return out
for name, d in lay['archetypes'].items():
    for n in d['slides']:
        idx = index(prs.slides[n-1])
        slots = d['slots']
        ids = []
        if 'items' in slots:
            for it in slots['items']:
                ids += [v for k, v in it.items() if k != 'image']
        else:
            ids = [v for v in slots.values() if isinstance(v, int)]
        ids += slots.get('sparklines', [])
        missing = [i for i in ids if i not in idx]
        assert not missing, f"{name} slide {n} missing {missing}"
print('layouts-ok', len(lay['archetypes']))
PY
```

Expected: `layouts-ok 7`.

---

### Task 2: Implement `build_deck.py`

**Files:**
- Create: `aiworker-server/src/main/resources/skills/deck-studio/scripts/build_deck.py`
- Create: `aiworker-server/src/main/resources/skills/deck-studio/examples/report.json`
- Create: `aiworker-server/src/main/resources/skills/deck-studio/tests/test_build_deck.py`

**Interfaces:**
- Produces: `build(deck_path: Path, out_path: Path, template_path: Path | None = None) -> dict`
- CLI: `python scripts/build_deck.py --deck <json> --out <pptx> [--template <pptx>]`
- On failure: exit code 2 and `ERROR: <actionable Chinese message>` on stderr.

- [ ] **Step 1: Write the renderer**

```python
#!/usr/bin/env python3
"""Render deck.json into a polished PPTX using curated template pages."""
from __future__ import annotations

import argparse
import copy
import json
import math
import os
import sys
import tempfile
from pathlib import Path

from PIL import Image
from pptx import Presentation
from pptx.chart.data import CategoryChartData
from pptx.enum.shapes import MSO_SHAPE_TYPE
from pptx.oxml.ns import qn
from pptx.oxml.xmlchemy import OxmlElement

SKILL_ROOT = Path(__file__).resolve().parent.parent
LAYOUTS_PATH = SKILL_ROOT / "references" / "layouts.json"
SCENARIO_PAGES = {"report": 10, "proposal": 14, "training": 18}
MAX_BYTES = 20 * 1024 * 1024
LEFTOVERS = (
    "Lorem ipsum", "汇报人：xxx", "项目A销量", "项目B销量", "项目C销量",
    "项目D销量", "项目E销量", "项目各月销量", "LOGO",
)
LIMITS = {
    "cover.title": 11, "cover.year": 4, "cover.author": 10, "cover.logo": 12,
    "toc.title": 10, "toc.desc": 36,
    "points4.header": 6, "points4.subheader": 14,
    "points4.title": 8, "points4.sub": 14,
    "themes4.header": 6, "themes4.subheader": 14,
    "themes4.title": 8, "themes4.sub": 14,
    "section.number": 2, "section.title": 6, "section.subtitle": 18,
    "chart.title": 8, "chart.chartTitle": 16,
    "chart.kpiValue": 6, "chart.kpiLabel": 6,
    "ending.title": 5, "ending.subtitle": 30,
    "ending.author": 10, "ending.logo": 12,
}


class DeckError(Exception):
    pass


def fail(message: str) -> None:
    raise DeckError(message)


def load_layouts() -> dict:
    return json.loads(LAYOUTS_PATH.read_text(encoding="utf-8"))


def resolve_page_target(meta: dict) -> int:
    raw = meta.get("pageTarget")
    if raw in (None, ""):
        raw = SCENARIO_PAGES.get(str(meta.get("scenario", "report")), 10)
    try:
        value = int(raw)
    except (TypeError, ValueError):
        fail(f"meta.pageTarget 必须是整数，当前为：{raw!r}")
    return max(6, min(30, value))


def require_text(item: dict, key: str, where: str) -> str:
    value = item.get(key)
    if value is None or str(value).strip() == "":
        fail(f"{where} 缺少必填字段 {key}")
    return str(value).strip()


def require_items(item: dict, count: int, where: str) -> list:
    items = item.get("items") or []
    if len(items) != count:
        fail(f"{where} 的 items 需要 {count} 项，当前 {len(items)} 项")
    return items


def shape_index(slide) -> dict:
    result = {}
    def walk(shapes):
        for shape in shapes:
            result[shape.shape_id] = shape
            if shape.shape_type == MSO_SHAPE_TYPE.GROUP:
                walk(shape.shapes)
    walk(slide.shapes)
    return result


def need(index: dict, shape_id, where: str):
    shape = index.get(int(shape_id))
    if shape is None:
        fail(f"{where}: 模板形状 id={shape_id} 不存在")
    return shape


def set_text(shape, value) -> None:
    if not shape.has_text_frame:
        fail(f"形状 id={shape.shape_id} 不是文本框")
    text = "" if value is None else str(value)
    tf = shape.text_frame
    template = copy.deepcopy(tf.paragraphs[0]._p)
    body = tf._txBody
    for child in list(body):
        if child.tag == qn("a:p"):
            body.remove(child)
    for line in text.split("\n"):
        para = copy.deepcopy(template)
        for child in list(para):
            if child.tag not in (qn("a:pPr"), qn("a:r"), qn("a:endParaRPr")):
                para.remove(child)
        runs = para.findall(qn("a:r"))
        for extra in runs[1:]:
            para.remove(extra)
        if runs:
            node = runs[0].find(qn("a:t"))
            if node is None:
                node = OxmlElement("a:t")
                runs[0].append(node)
            node.text = line
            node.set("{http://www.w3.org/XML/1998/namespace}space", "preserve")
        else:
            run = OxmlElement("a:r")
            rpr = para.find(qn("a:rPr"))
            if rpr is not None:
                run.append(copy.deepcopy(rpr))
            node = OxmlElement("a:t")
            node.text = line
            run.append(node)
            para.append(run)
        body.append(para)


def checked_text(index: dict, shape_id, value, limit: int, where: str, slot: str) -> None:
    text = "" if value is None else str(value)
    if limit and len(text) > limit:
        fail(f"{where} 的 {slot} 超长：{len(text)} 字 > {limit} 字（{text[:24]}…）")
    set_text(need(index, shape_id, where), text)


def remove_shape(index: dict, shape_id) -> None:
    shape = index.get(int(shape_id))
    if shape is not None:
        element = shape._element
        element.getparent().remove(element)


def strip_chart_annotations(chart) -> None:
    space = chart._chartSpace
    node = space.find(qn("c:userShapes"))
    if node is None:
        return
    rel_id = node.get(qn("r:id"))
    space.remove(node)
    if rel_id:
        try:
            chart.part.drop_rel(rel_id)
        except KeyError:
            pass


def fill_chart(shape, spec: dict, where: str) -> None:
    categories = [str(c) for c in spec.get("categories") or []]
    series = spec.get("series") or []
    if not 2 <= len(categories) <= 12:
        fail(f"{where} 的 chart.categories 需要 2–12 项，当前 {len(categories)} 项")
    if len(series) != 1:
        fail(f"{where} 的 chart.series 只允许 1 组（模板为单系列面积图），当前 {len(series)} 组；"
             "需要对比时改为两页图表，或把对比值放进 KPI / sparkline")
    for s in series:
        values = s.get("values") or []
        if len(values) != len(categories):
            fail(f"{where} 的系列「{s.get('name', '')}」有 {len(values)} 个值，与 {len(categories)} 个分类不一致")
        for v in values:
            if not isinstance(v, (int, float)):
                fail(f"{where} 的系列「{s.get('name', '')}」包含非数值 {v!r}")
    data = CategoryChartData()
    data.categories = categories
    for s in series:
        data.add_series(str(s.get("name") or "数值"), [float(v) for v in s["values"]])
    shape.chart.replace_data(data)
    strip_chart_annotations(shape.chart)


def resample(values: list, size: int = 7) -> list:
    if not values:
        return [0] * size
    if len(values) == 1:
        return [values[0]] * size
    out = []
    for i in range(size):
        pos = i * (len(values) - 1) / (size - 1)
        lo = int(math.floor(pos))
        hi = min(lo + 1, len(values) - 1)
        frac = pos - lo
        out.append(round(values[lo] * (1 - frac) + values[hi] * frac, 3))
    return out


def replace_picture(slide, shape, image_path: Path, where: str) -> None:
    if not image_path.is_file():
        fail(f"{where} 的图片不存在：{image_path}")
    left, top, width, height = shape.left, shape.top, shape.width, shape.height
    ratio = width / height
    with Image.open(image_path) as src:
        image = src.convert("RGB")
        w, h = image.size
        if w / h > ratio:
            new_w = int(h * ratio)
            box = ((w - new_w) // 2, 0, (w + new_w) // 2, h)
        else:
            new_h = int(w / ratio)
            box = (0, (h - new_h) // 2, w, (h + new_h) // 2)
        image = image.crop(box)
        image.thumbnail((1600, 1600), Image.LANCZOS)
        fd, tmp_name = tempfile.mkstemp(suffix=".jpg")
        os.close(fd)
        image.save(tmp_name, "JPEG", quality=88, optimize=True)
        image.close()
    try:
        new_pic = slide.shapes.add_picture(tmp_name, left, top, width, height)
        shape._element.addprevious(new_pic._element)
        shape._element.getparent().remove(shape._element)
    finally:
        Path(tmp_name).unlink(missing_ok=True)


def fill_cover(item, meta, slide, layout, index, where) -> None:
    slots = layout["slots"]
    checked_text(index, slots["title"], require_text(item, "title", where), LIMITS["cover.title"], where, "title")
    checked_text(index, slots["year"], require_text(item, "year", where), LIMITS["cover.year"], where, "year")
    checked_text(index, slots["author"], require_text(item, "author", where), LIMITS["cover.author"], where, "author")
    checked_text(index, slots["logo"], item.get("logo") or meta.get("brand") or "", LIMITS["cover.logo"], where, "logo")
    if item.get("image"):
        replace_picture(slide, need(index, slots["image"], where), resolve_image(item["image"], where), where)


def fill_toc(item, meta, slide, layout, index, where) -> None:
    for i, entry in enumerate(require_items(item, 4, where), 1):
        slot = layout["slots"]["items"][i - 1]
        checked_text(index, slot["title"], require_text(entry, "title", f"{where} 第{i}项"), LIMITS["toc.title"], where, f"items[{i}].title")
        checked_text(index, slot["desc"], require_text(entry, "desc", f"{where} 第{i}项"), LIMITS["toc.desc"], where, f"items[{i}].desc")


def fill_points4(item, meta, slide, layout, index, where) -> None:
    slots = layout["slots"]
    checked_text(index, slots["header"], item.get("header", "核心内容"), LIMITS["points4.header"], where, "header")
    checked_text(index, slots["subheader"], item.get("subheader", "KEY POINTS"), LIMITS["points4.subheader"], where, "subheader")
    for i, entry in enumerate(require_items(item, 4, where), 1):
        slot = slots["items"][i - 1]
        checked_text(index, slot["num"], entry.get("number") or f"{i:02d}", 2, where, f"items[{i}].number")
        checked_text(index, slot["title"], require_text(entry, "title", f"{where} 第{i}项"), LIMITS["points4.title"], where, f"items[{i}].title")
        checked_text(index, slot["sub"], entry.get("sub", ""), LIMITS["points4.sub"], where, f"items[{i}].sub")


def fill_themes4(item, meta, slide, layout, index, where) -> None:
    slots = layout["slots"]
    checked_text(index, slots["header"], item.get("header", "重点方向"), LIMITS["themes4.header"], where, "header")
    checked_text(index, slots["subheader"], item.get("subheader", "KEY THEMES"), LIMITS["themes4.subheader"], where, "subheader")
    for i, entry in enumerate(require_items(item, 4, where), 1):
        slot = slots["items"][i - 1]
        checked_text(index, slot["num"], entry.get("number") or f"{i:02d}", 2, where, f"items[{i}].number")
        checked_text(index, slot["title"], require_text(entry, "title", f"{where} 第{i}项"), LIMITS["themes4.title"], where, f"items[{i}].title")
        checked_text(index, slot["sub"], entry.get("sub", ""), LIMITS["themes4.sub"], where, f"items[{i}].sub")
        if entry.get("image"):
            replace_picture(slide, need(index, slot["image"], where), resolve_image(entry["image"], where), where)


def fill_section(item, meta, slide, layout, index, where) -> None:
    slots = layout["slots"]
    checked_text(index, slots["number"], require_text(item, "number", where), LIMITS["section.number"], where, "number")
    checked_text(index, slots["title"], require_text(item, "title", where), LIMITS["section.title"], where, "title")
    checked_text(index, slots["subtitle"], item.get("subtitle", ""), LIMITS["section.subtitle"], where, "subtitle")


def fill_chart_page(item, meta, slide, layout, index, where) -> None:
    slots = layout["slots"]
    checked_text(index, slots["title"], require_text(item, "title", where), LIMITS["chart.title"], where, "title")
    chart_spec = item.get("chart") or fail(f"{where} 缺少 chart")
    checked_text(index, slots["chartTitle"], require_text(chart_spec, "title", f"{where} chart"), LIMITS["chart.chartTitle"], where, "chart.title")
    kpis = item.get("kpis") or []
    if len(kpis) != 5:
        fail(f"{where} 的 kpis 需要 5 项，当前 {len(kpis)} 项")
    for i, kpi in enumerate(kpis, 1):
        slot = slots["kpis"][i - 1]
        checked_text(index, slot["value"], require_text(kpi, "value", f"{where} KPI{i}"), LIMITS["chart.kpiValue"], where, f"kpis[{i}].value")
        checked_text(index, slot["label"], require_text(kpi, "label", f"{where} KPI{i}"), LIMITS["chart.kpiLabel"], where, f"kpis[{i}].label")
    fill_chart(need(index, slots["chart"], where), chart_spec, where)
    for shape_id in layout.get("remove", []):
        remove_shape(index, shape_id)
    first = chart_spec["series"][0]["values"]
    spark_spec = {
        "categories": [str(i + 1) for i in range(7)],
        "series": [{"name": str(chart_spec["series"][0].get("name") or "趋势"), "values": resample(first, 7)}],
    }
    for shape_id in slots.get("sparklines", []):
        shape = index.get(int(shape_id))
        if shape is not None and shape.has_chart:
            fill_chart(shape, spark_spec, where)


def fill_ending(item, meta, slide, layout, index, where) -> None:
    slots = layout["slots"]
    checked_text(index, slots["title"], require_text(item, "title", where), LIMITS["ending.title"], where, "title")
    checked_text(index, slots["subtitle"], item.get("subtitle", ""), LIMITS["ending.subtitle"], where, "subtitle")
    checked_text(index, slots["author"], require_text(item, "author", where), LIMITS["ending.author"], where, "author")
    checked_text(index, slots["logo"], item.get("logo") or meta.get("brand") or "", LIMITS["ending.logo"], where, "logo")


FILLERS = {
    "cover": fill_cover,
    "toc": fill_toc,
    "points4": fill_points4,
    "themes4": fill_themes4,
    "section": fill_section,
    "chart": fill_chart_page,
    "ending": fill_ending,
}


_deck_dir = Path(".")


def resolve_image(path: str, where: str) -> Path:
    candidate = Path(path)
    if not candidate.is_absolute():
        candidate = _deck_dir / candidate
    return candidate.resolve()


def validate_structure(slides: list, target: int) -> None:
    if len(slides) != target:
        fail(
            f"页数不符：deck.json 有 {len(slides)} 页，目标 {target} 页。"
            f"请增删内容页（封面/目录/章节页/结尾页都计入页数），不要靠注水补页。"
        )
    archetypes = [str(s.get("archetype") or "") for s in slides]
    if archetypes[0] != "cover":
        fail("第 1 页必须是 cover")
    if archetypes[-1] != "ending":
        fail("最后一页必须是 ending")
    for name in ("cover", "toc", "ending"):
        if archetypes.count(name) > 1:
            fail(f"archetype={name} 只能出现一次，当前出现 {archetypes.count(name)} 次")
    if archetypes.count("section") >= 2 and "toc" not in archetypes:
        fail("两个及以上 section 时必须包含 toc 目录页")


def texts_of(slide) -> list:
    result = []
    def walk(shapes):
        for shape in shapes:
            if shape.has_text_frame and shape.text_frame.text.strip():
                result.append(shape.text_frame.text)
            if shape.shape_type == MSO_SHAPE_TYPE.GROUP:
                walk(shape.shapes)
    walk(slide.shapes)
    return result


def scan_leftovers(prs) -> list:
    hits = []
    for i, slide in enumerate(prs.slides, 1):
        for text in texts_of(slide):
            for marker in LEFTOVERS:
                if marker in text:
                    hits.append(f"第{i}页残留「{marker}」：{text[:30]}")
    return hits


def build(deck_path: Path, out_path: Path, template_path: Path | None = None) -> dict:
    global _deck_dir
    deck_path = Path(deck_path).resolve()
    out_path = Path(out_path).resolve()
    spec = json.loads(deck_path.read_text(encoding="utf-8"))
    meta = spec.get("meta") or {}
    slides = spec.get("slides") or fail("deck.json 缺少 slides")
    target = resolve_page_target(meta)
    validate_structure(slides, target)
    layouts = load_layouts()
    template = Path(template_path).resolve() if template_path else SKILL_ROOT / layouts["template"]
    if not template.is_file():
        fail(f"模板不存在：{template}")
    prs = Presentation(str(template))
    _deck_dir = deck_path.parent

    chosen = []
    used = set()
    for position, item in enumerate(slides, 1):
        archetype = str(item.get("archetype") or "")
        layout = layouts["archetypes"].get(archetype)
        if layout is None:
            fail(f"第 {position} 页不支持 archetype={archetype!r}，可选：{', '.join(layouts['archetypes'])}")
        candidates = [n for n in layout["slides"] if n not in used]
        if not candidates:
            fail(f"第 {position} 页（{archetype}）超出模板池：该版式最多 {len(layout['slides'])} 页，请合并内容或换版式")
        slide_no = candidates[0]
        used.add(slide_no)
        chosen.append((item, layout, prs.slides[slide_no - 1], f"第 {position} 页（{archetype}）"))

    ordered_ids = []
    for item, layout, slide, where in chosen:
        index = shape_index(slide)
        FILLERS[item["archetype"]](item, meta, slide, layout, index, where)
        ordered_ids.append(slide.slide_id)

    keep_ids = set(ordered_ids)
    sld_id_list = prs.slides._sldIdLst
    for sld_id in list(sld_id_list):
        if int(sld_id.id) not in keep_ids:
            prs.part.drop_rel(sld_id.rId)
            sld_id_list.remove(sld_id)
    by_id = {int(sld.id): sld for sld in sld_id_list}
    for sld in list(sld_id_list):
        sld_id_list.remove(sld)
    for slide_id in ordered_ids:
        sld_id_list.append(by_id[slide_id])

    out_path.parent.mkdir(parents=True, exist_ok=True)
    prs.save(str(out_path))

    size = out_path.stat().st_size
    if size > MAX_BYTES:
        fail(f"输出 {size / 1048576:.1f} MB 超过 20 MB 上限，请减少或压缩配图")
    leftovers = scan_leftovers(Presentation(str(out_path)))
    if leftovers:
        fail("模板占位文字未替换：" + "；".join(leftovers[:5]))

    return {
        "ok": True,
        "output": str(out_path),
        "slides": len(ordered_ids),
        "pageTarget": target,
        "sizeMB": round(size / 1048576, 2),
        "archetypes": [item["archetype"] for item, _, _, _ in chosen],
    }


def main(argv=None) -> int:
    parser = argparse.ArgumentParser(description="Build a polished PPTX from deck.json")
    parser.add_argument("--deck", required=True)
    parser.add_argument("--out", help="Output .pptx path; defaults to the deck path with a .pptx suffix")
    parser.add_argument("--template")
    args = parser.parse_args(argv)
    deck = Path(args.deck).resolve()
    out = Path(args.out).resolve() if args.out else deck.with_suffix(".pptx")
    try:
        summary = build(deck, out, Path(args.template) if args.template else None)
    except DeckError as exc:
        print(f"ERROR: {exc}", file=sys.stderr)
        return 2
    print(json.dumps(summary, ensure_ascii=False))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
```

- [ ] **Step 2: Write the 10-page example**

```json
{
  "meta": {
    "title": "2026 年度工作汇报",
    "scenario": "report",
    "pageTarget": 10,
    "brand": "AIWorker"
  },
  "slides": [
    {
      "archetype": "cover",
      "year": "2026",
      "title": "2026年度工作汇报",
      "author": "汇报人：张三",
      "logo": "AIWorker"
    },
    {
      "archetype": "toc",
      "items": [
        { "title": "年度工作回顾", "desc": "回顾全年目标完成情况与关键里程碑" },
        { "title": "关键指标趋势", "desc": "交付量、按期率、质量与满意度走势" },
        { "title": "下一步计划", "desc": "聚焦流程、平台、人才与数据四项举措" },
        { "title": "保障措施", "desc": "组织机制、预算投入与风险应对安排" }
      ]
    },
    {
      "archetype": "section",
      "number": "01",
      "title": "年度工作回顾",
      "subtitle": "2026.01 — 2026.11"
    },
    {
      "archetype": "points4",
      "header": "核心成果",
      "subheader": "KEY RESULTS",
      "items": [
        { "title": "交付效率提升", "sub": "EFFICIENCY" },
        { "title": "质量稳步改善", "sub": "QUALITY" },
        { "title": "成本持续优化", "sub": "COST" },
        { "title": "团队能力升级", "sub": "TALENT" }
      ]
    },
    {
      "archetype": "chart",
      "title": "关键指标趋势",
      "chart": {
        "title": "月度交付量",
        "categories": ["1月", "2月", "3月", "4月", "5月", "6月", "7月", "8月", "9月", "10月", "11月", "12月"],
        "series": [
          { "name": "交付量", "values": [72, 78, 85, 91, 96, 102, 108, 115, 121, 128, 132, 138] }
        ]
      },
      "kpis": [
        { "value": "1,280", "label": "交付总量" },
        { "value": "96.4%", "label": "按期率" },
        { "value": "38天", "label": "平均周期" },
        { "value": "4.2", "label": "缺陷密度" },
        { "value": "92分", "label": "满意度" }
      ]
    },
    {
      "archetype": "section",
      "number": "02",
      "title": "下一步计划",
      "subtitle": "2027 年重点方向"
    },
    {
      "archetype": "points4",
      "header": "重点举措",
      "subheader": "KEY ACTIONS",
      "items": [
        { "title": "流程标准化", "sub": "PROCESS" },
        { "title": "平台一体化", "sub": "PLATFORM" },
        { "title": "人才梯队化", "sub": "PEOPLE" },
        { "title": "数据资产化", "sub": "DATA" }
      ]
    },
    {
      "archetype": "chart",
      "title": "目标与基线",
      "chart": {
        "title": "季度目标进度",
        "categories": ["Q1", "Q2", "Q3", "Q4"],
        "series": [
          { "name": "目标值", "values": [320, 350, 380, 410] }
        ]
      },
      "kpis": [
        { "value": "1,500", "label": "年度目标" },
        { "value": "98%", "label": "目标按期率" },
        { "value": "30天", "label": "周期目标" },
        { "value": "3.8", "label": "质量目标" },
        { "value": "95分", "label": "满意度目标" }
      ]
    },
    {
      "archetype": "themes4",
      "header": "重点方向",
      "subheader": "KEY THEMES",
      "items": [
        { "title": "客户成功", "sub": "CUSTOMER" },
        { "title": "产品创新", "sub": "PRODUCT" },
        { "title": "组织效能", "sub": "ORGANIZATION" },
        { "title": "生态协同", "sub": "ECOSYSTEM" }
      ]
    },
    {
      "archetype": "ending",
      "title": "感谢聆听",
      "subtitle": "2026 年度工作汇报 · 张三",
      "author": "汇报人：张三",
      "logo": "AIWorker"
    }
  ]
}
```

- [ ] **Step 3: Write renderer tests**

```python
import copy
import json
import sys
import tempfile
import unittest
from pathlib import Path

from pptx import Presentation

SKILL = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(SKILL / "scripts"))
import build_deck  # noqa: E402


class BuildDeckTest(unittest.TestCase):
    def test_page_target_clamp(self):
        self.assertEqual(build_deck.resolve_page_target({"pageTarget": 99}), 30)
        self.assertEqual(build_deck.resolve_page_target({"pageTarget": 2}), 6)
        self.assertEqual(build_deck.resolve_page_target({"scenario": "proposal"}), 14)

    def test_builds_ten_page_example(self):
        out = Path(tempfile.mkdtemp()) / "report.pptx"
        summary = build_deck.build(SKILL / "examples" / "report.json", out)
        self.assertEqual(summary["slides"], 10)
        prs = Presentation(str(out))
        self.assertEqual(len(prs.slides), 10)
        texts = "\n".join(build_deck.texts_of(slide) for slide in prs.slides)
        self.assertIn("2026年度工作汇报", texts)
        self.assertNotIn("Lorem ipsum", texts)
        self.assertNotIn("LOGO", texts)
        charts = sum(1 for slide in prs.slides for sh in build_deck.shape_index(slide).values() if sh.has_chart)
        self.assertGreaterEqual(charts, 2)

    def test_rejects_wrong_page_count(self):
        spec = json.loads((SKILL / "examples" / "report.json").read_text(encoding="utf-8"))
        spec = copy.deepcopy(spec)
        spec["slides"].pop()
        deck = Path(tempfile.mkdtemp()) / "bad.json"
        deck.write_text(json.dumps(spec, ensure_ascii=False), encoding="utf-8")
        with self.assertRaises(build_deck.DeckError) as ctx:
            build_deck.build(deck, deck.with_suffix(".pptx"))
        self.assertIn("页数不符", str(ctx.exception))


if __name__ == "__main__":
    unittest.main()
```

- [ ] **Step 4: Run tests**

Run: `python -m unittest discover -s aiworker-server/src/main/resources/skills/deck-studio/tests -v`
Expected: 3 tests pass.

---

### Task 3: Implement `preview.py`

**Files:**
- Create: `aiworker-server/src/main/resources/skills/deck-studio/scripts/export_png.ps1`
- Create: `aiworker-server/src/main/resources/skills/deck-studio/scripts/preview.py`

**Interfaces:**
- CLI: `python scripts/preview.py --pptx <file> --out <dir> [--no-sheet]`
- Produces: `slide-01.png` … and `sheet-1.png` (2×3 montage), prints JSON `{ok,pages,dir,sheets}`.

- [ ] **Step 1: Write the COM exporter**

```powershell
param(
    [Parameter(Mandatory=$true)][string]$Pptx,
    [Parameter(Mandatory=$true)][string]$OutDir,
    [int]$Width = 1280,
    [int]$Height = 720
)
$ErrorActionPreference = "Stop"
$pptxPath = (Resolve-Path $Pptx).Path
if (!(Test-Path $OutDir)) { New-Item -ItemType Directory -Path $OutDir | Out-Null }
$outPath = (Resolve-Path $OutDir).Path
$app = $null
$pres = $null
try {
    $app = New-Object -ComObject PowerPoint.Application
    $pres = $app.Presentations.Open($pptxPath, $true, $false, $false)
    $count = $pres.Slides.Count
    for ($i = 1; $i -le $count; $i++) {
        $file = Join-Path $outPath ("slide-{0:D2}.png" -f $i)
        $pres.Slides.Item($i).Export($file, "PNG", $Width, $Height)
    }
    Write-Output ("exported=" + $count)
} finally {
    if ($pres -ne $null) { $pres.Close() }
    if ($app -ne $null) { $app.Quit() }
    [System.Runtime.Interopservices.Marshal]::ReleaseComObject($app) | Out-Null
    [GC]::Collect()
}
```

- [ ] **Step 2: Write the preview wrapper**

```python
#!/usr/bin/env python3
"""Export PPTX slides to PNG and build contact sheets for visual review."""
from __future__ import annotations

import argparse
import json
import math
import platform
import shutil
import subprocess
import sys
import tempfile
from pathlib import Path

from PIL import Image, ImageDraw

SCRIPT_DIR = Path(__file__).resolve().parent


def export_png(pptx: Path, out_dir: Path) -> int:
    if platform.system() != "Windows":
        raise RuntimeError("PNG 预览需要 Windows + PowerPoint；PPTX 本身已生成，可跳过预览直接交付")
    powershell = shutil.which("powershell") or shutil.which("pwsh")
    if not powershell:
        raise RuntimeError("未找到 powershell，无法调用 PowerPoint 导出预览")
    out_dir.mkdir(parents=True, exist_ok=True)
    result = subprocess.run(
        [powershell, "-NoProfile", "-ExecutionPolicy", "Bypass", "-File",
         str(SCRIPT_DIR / "export_png.ps1"), "-Pptx", str(pptx), "-OutDir", str(out_dir)],
        capture_output=True, text=True, timeout=300,
    )
    if result.returncode != 0:
        raise RuntimeError((result.stderr or result.stdout or "PowerPoint 导出失败").strip())
    return len(list(out_dir.glob("slide-*.png")))


def make_sheets(pngs: list, out_dir: Path, cols: int = 2, rows: int = 3) -> list:
    per_sheet = cols * rows
    sheets = []
    for start in range(0, len(pngs), per_sheet):
        chunk = pngs[start:start + per_sheet]
        cell_w, cell_h, pad = 640, 360, 16
        width = cols * cell_w + (cols + 1) * pad
        height = rows * (cell_h + 28) + (rows + 1) * pad
        sheet = Image.new("RGB", (width, height), "#F3F5F9")
        draw = ImageDraw.Draw(sheet)
        for i, png in enumerate(chunk):
            row, col = divmod(i, cols)
            x = pad + col * (cell_w + pad)
            y = pad + row * (cell_h + 28 + pad)
            with Image.open(png) as image:
                image = image.convert("RGB")
                image.thumbnail((cell_w, cell_h), Image.LANCZOS)
                sheet.paste(image, (x + (cell_w - image.width) // 2, y))
            draw.text((x, y + cell_h + 6), png.stem, fill="#333333")
        target = out_dir / f"sheet-{len(sheets) + 1}.png"
        sheet.save(target)
        sheets.append(str(target))
    return sheets


def main(argv=None) -> int:
    parser = argparse.ArgumentParser(description="Export PPTX slides to PNG")
    parser.add_argument("--pptx", required=True)
    parser.add_argument("--out", help="Output directory; defaults to <pptx dir>/<pptx stem>-preview")
    parser.add_argument("--no-sheet", action="store_true")
    args = parser.parse_args(argv)
    pptx = Path(args.pptx).resolve()
    out_dir = Path(args.out).resolve() if args.out else pptx.parent / f"{pptx.stem}-preview"
    try:
        count = export_png(pptx, out_dir)
        sheets = [] if args.no_sheet else make_sheets(sorted(out_dir.glob("slide-*.png")), out_dir)
    except Exception as exc:
        print(f"ERROR: {exc}", file=sys.stderr)
        return 3
    print(json.dumps({"ok": True, "pages": count, "dir": str(out_dir), "sheets": sheets}, ensure_ascii=False))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
```

- [ ] **Step 3: Verify export**

Run:

```bash
python aiworker-server/src/main/resources/skills/deck-studio/scripts/preview.py \
  --pptx logs/deck-studio/report.pptx \
  --out logs/deck-studio/preview
```

Expected: JSON with `"pages": 10`, 10 PNGs, 2 sheets. (Run after Task 2 produced the deck.)

---

### Task 4: Write `SKILL.md`

**Files:**
- Create: `aiworker-server/src/main/resources/skills/deck-studio/SKILL.md`

**Interfaces:**
- Frontmatter `dependencies.tools` must match runtime tool names; the admin still has to bind the same tools on the employee.

- [ ] **Step 1: Write the skill instructions**

````markdown
---
name: deck-studio
description: "Build an editable, professionally laid-out PowerPoint (.pptx) from structured content by cloning curated pages of a corporate template. Use whenever the user asks for 演示文稿 / 幻灯片 / PPT / 汇报材料 with good visual design. Produces deck.json → .pptx → optional PNG preview."
dependencies:
  commands:
    - python
  tools:
    - runSkillScript
    - send_file
    - web_search
    - write_file
platforms:
  - windows
---

# Deck Studio

把结构化内容渲染成**可编辑**的精美 PPTX：版式来自真实企业模板，文字、图表、图片都能在 PowerPoint 里直接修改。

## 何时使用

- 用户要做工作汇报、年度总结、方案/路演/提案、培训/分享等演示文稿。
- 用户抱怨现有 PPT 排版差、想要"好看一点"的成品。

## 交付流程（必须按顺序）

1. **确认约束**：场景、听众、页数。用户指定页数就用它（6–30）；未指定按场景默认：工作汇报 10 页、方案/提案 14 页、培训 18 页。
2. **列大纲**：先扣固定页：封面 1、结尾 1、目录 1（≥2 个章节时）、每章节分隔页 1。剩余页数按章节权重分配。内容超出容量就合并，页数多于内容就补"附录"页，禁止注水。
3. **收集事实**：需要外部信息时用 `web_search`。配图默认沿用模板自带照片；用户明确要求替换且已有可用图片路径时，把路径写进 `images`。禁止编造数字、客户名、引用。
4. **写 deck.json**：用 `write_file` 写工作区相对路径（如 `decks/<slug>.json`）。返回的 `message` 里带着落盘绝对路径（`Created: …`），**把这个绝对路径记住**，后面构建、预览、交付都用它。图片放同目录 `images/`，JSON 里写相对路径。
5. **构建**（`--out` 可省略，默认在同目录生成同名 `.pptx`）：

```json
{"skillName":"deck-studio","scriptPath":"scripts/build_deck.py","args":["--deck","<deck.json 绝对路径>"],"timeoutSeconds":180}
```

   成功时 stdout 是 JSON，`output` 就是生成的 `.pptx` 绝对路径。
   `build_deck.py` 会校验页数、字段长度、图表数据和模板占位残留；失败时读 stderr 的 `ERROR:` 修正 JSON 后重跑，最多 3 次。
6. **预览**（`--out` 可省略，默认输出到 `<pptx 目录>/<文件名>-preview`）：

```json
{"skillName":"deck-studio","scriptPath":"scripts/preview.py","args":["--pptx","<build 返回的 output>"],"timeoutSeconds":180}
```

   成功时返回 `{ok, pages, dir, sheets}`。预览失败不阻塞交付；直接说明"当前环境无法生成预览"。
7. **交付**：构建成功后用 `send_file` 发送 `output` 绝对路径，并在回复中保留返回的下载 URL。需要用户确认版式时再发送 `sheet-*.png`。
8. **不要**调用 `image_analyze` 分析这些预览图——它只能读取用户上传到会话里的图片，读不到服务器文件。

## 页面容量

| archetype | 用途 | 每页容量 | 模板池上限 |
|---|---|---|---|
| cover | 封面 | 年份 / 标题 / 汇报人 / LOGO | 1 |
| toc | 目录 | 4 个章节 | 1 |
| section | 章节分隔 | 编号 / 标题 / 副标题 | 8 |
| points4 | 四点要点 | 4 条（标题 + 英文副标） | 8 |
| themes4 | 图文四宫格 | 4 条（可选配图） | 6 |
| chart | 趋势图 + KPI | 1 张图（单系列，2–12 类）+ 5 个 KPI | 6 |
| ending | 结尾 | 标题 / 副标题 / 汇报人 / LOGO | 1 |

## deck.json 结构

```json
{
  "meta": {"title": "2026 年度工作汇报", "scenario": "report", "pageTarget": 10, "brand": "AIWorker"},
  "slides": [
    {"archetype": "cover", "year": "2026", "title": "2026年度工作汇报", "author": "汇报人：张三", "logo": "AIWorker"},
    {"archetype": "toc", "items": [{"title": "年度工作回顾", "desc": "回顾目标完成情况"}, "...共 4 项"]},
    {"archetype": "section", "number": "01", "title": "年度工作回顾", "subtitle": "2026.01 — 2026.11"},
    {"archetype": "points4", "header": "核心成果", "subheader": "KEY RESULTS",
     "items": [{"title": "交付效率提升", "sub": "EFFICIENCY"}, "...共 4 项"]},
    {"archetype": "themes4", "header": "重点方向", "subheader": "KEY THEMES",
     "items": [{"title": "客户成功", "sub": "CUSTOMER", "image": "images/a.jpg"}, "...共 4 项"]},
    {"archetype": "chart", "title": "关键指标趋势",
     "chart": {"title": "月度交付量", "categories": ["1月", "2月"], "series": [{"name": "交付量", "values": [72, 78]}]},
     "kpis": [{"value": "1,280", "label": "交付总量"}, "...共 5 项"]},
    {"archetype": "ending", "title": "感谢聆听", "subtitle": "2026 年度工作汇报", "author": "汇报人：张三", "logo": "AIWorker"}
  ]
}
```

## 文案限制（超出会构建失败）

- 标题必须短：cover ≤11 字、section ≤6 字、points4/themes4 ≤8 字、chart 页标题 ≤8 字、ending ≤5 字。
- 目录标题 ≤10 字、描述 ≤36 字；points4/themes4 英文副标 ≤14 字符（中文 ≤9 字）。
- KPI 数值 ≤6 字符、标签 ≤6 字；图表标题 ≤16 字。
- 同一张图里系列名和分类必须一一对应；分类 2–12 个；**只允许 1 组系列**（模板为单系列面积图，多系列会失败）。
- 封面/结尾必须给 `author` 和 `logo`；模板里的 "LOGO" 不能留。

## 失败处理

- `页数不符`：按目标页数增删内容页；固定页也计数。
- `超出模板池`：说明某种版式用太多，合并内容或换版式；不要改 layouts.json。
- `输出 … 超过 20 MB`：减少配图或换更小的图。
- `模板形状 id=… 不存在`：模板被改动过，重新生成 template-sm.pptx（见仓库计划）。
- `模板占位文字未替换`：检查对应页的必填字段。

## 员工配置（管理员一次性设置）

创建「PPT 设计师」数字员工：
1. 技能页勾选 `deck-studio`。
2. 工具页勾选：`runSkillScript`、`send_file`、`web_search`、`write_file`。
3. 系统提示词：先确认场景与页数，再列大纲，写完 deck.json 后构建、预览、交付；不要编造数据，不要输出 HTML 版 PPT。

技能依赖检查只检查工具是否注册，不代表员工已绑定——两边都要勾。
````

- [ ] **Step 2: Sanity-check frontmatter**

Run: `python - <<'PY' ...` (optional) or simply confirm the YAML parses as the other skills do. The `description` is quoted and contains no unescaped quotes.

---

### Task 5: Wire `timeoutSeconds` into `runSkillScript`

**Files:**
- Modify: `aiworker-server/src/main/java/com/aiworker/skill/runtime/SkillScriptExecutionService.java`
- Modify: `aiworker-server/src/main/java/com/aiworker/tool/builtin/SkillScriptTool.java`
- Create: `aiworker-server/src/test/java/com/aiworker/skill/runtime/SkillScriptExecutionServiceTimeoutTest.java`

**Interfaces:**
- `SkillScriptExecutionService.execute(Path, List<String>, Map<String,String>, Long)` — new overload; null/≤0 → 30 s; values >600 → 600 s.
- `SkillScriptTool.runSkillScript(..., Long timeoutSeconds, ToolContext ctx)` — optional tool parameter.

- [ ] **Step 1: Add the clamp + overload**

In `SkillScriptExecutionService`:

```java
    static long clampTimeout(Long timeoutSeconds) {
        if (timeoutSeconds == null || timeoutSeconds <= 0) {
            return DEFAULT_TIMEOUT_SECONDS;
        }
        return Math.min(timeoutSeconds, MAX_TIMEOUT_SECONDS);
    }

    public ScriptResult execute(Path scriptPath, List<String> args, Map<String, String> envVars,
                                Long timeoutSeconds) {
        return executeResolved(scriptPath, args, envVars, clampTimeout(timeoutSeconds), false);
    }
```

Change the existing `execute(Path, List, Map)` body to `return execute(scriptPath, args, envVars, null);` and change `executeCode`'s inline timeout block to `long timeout = clampTimeout(timeoutSeconds);`.

- [ ] **Step 2: Expose the parameter on the tool**

Add before `@Nullable ToolContext ctx`:

```java
        @JsonProperty(required = false)
        @JsonPropertyDescription("Optional timeout in seconds, clamped to 1-600. Default 30. Use 180 for PPT build/preview.")
        Long timeoutSeconds,
```

Change the call to `executionService.execute(resolvedPath, argList, envVars, timeoutSeconds);` and update the tool description's timeout line to:

```
Timeout: default 30 seconds; pass timeoutSeconds (max 600) for long builds.
```

- [ ] **Step 3: Test the clamp**

```java
package com.aiworker.skill.runtime;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class SkillScriptExecutionServiceTimeoutTest {

    @Test
    void defaultsToThirty() {
        assertEquals(30L, SkillScriptExecutionService.clampTimeout(null));
        assertEquals(30L, SkillScriptExecutionService.clampTimeout(0L));
        assertEquals(30L, SkillScriptExecutionService.clampTimeout(-5L));
    }

    @Test
    void acceptsInRange() {
        assertEquals(1L, SkillScriptExecutionService.clampTimeout(1L));
        assertEquals(180L, SkillScriptExecutionService.clampTimeout(180L));
        assertEquals(600L, SkillScriptExecutionService.clampTimeout(600L));
    }

    @Test
    void capsAboveMax() {
        assertEquals(600L, SkillScriptExecutionService.clampTimeout(999L));
    }
}
```

- [ ] **Step 4: Run the tests**

Run: `JAVA_HOME="D:/Tools/Java/jdk-21" mvn -pl aiworker-server -Dtest=SkillScriptExecutionServiceTimeoutTest,SkillScriptToolArgsTest test`
Expected: BUILD SUCCESS, all tests pass.

---

### Task 6: End-to-end verification

**Files:** none (verification only).

- [ ] **Step 1: Build the sample deck**

Run:

```bash
python aiworker-server/src/main/resources/skills/deck-studio/scripts/build_deck.py \
  --deck aiworker-server/src/main/resources/skills/deck-studio/examples/report.json \
  --out logs/deck-studio/report.pptx
```

Expected: JSON with `"ok": true`, `"slides": 10`, `"sizeMB"` < 20.

- [ ] **Step 2: Assert structure**

```bash
python - <<'PY'
import json
from pathlib import Path
from pptx import Presentation
p = Presentation('logs/deck-studio/report.pptx')
print('slides', len(p.slides), 'MB', round(Path('logs/deck-studio/report.pptx').stat().st_size/1048576,2))
charts = sum(1 for s in p.slides for sh in s.shapes if sh.has_chart)
pics = sum(1 for s in p.slides for sh in s.shapes if sh.shape_type == 13)
print('charts', charts, 'pictures', pics)
for i, s in enumerate(p.slides, 1):
    texts = [sh.text_frame.text.replace('\n',' ')[:26] for sh in s.shapes if sh.has_text_frame and sh.text_frame.text.strip()]
    print(i, texts[:4])
PY
```

Expected: 10 slides; ≥6 charts; >5 pictures; page 1 shows `2026年度工作汇报`; page 5 shows `关键指标趋势`; page 10 shows `感谢聆听`.

- [ ] **Step 3: Negative test**

```bash
python - <<'PY'
import json, subprocess, sys, tempfile
from pathlib import Path
spec = json.loads(Path('aiworker-server/src/main/resources/skills/deck-studio/examples/report.json').read_text(encoding='utf-8'))
spec['slides'].pop()
bad = Path(tempfile.mkdtemp())/'bad.json'
bad.write_text(json.dumps(spec, ensure_ascii=False), encoding='utf-8')
r = subprocess.run([sys.executable, 'aiworker-server/src/main/resources/skills/deck-studio/scripts/build_deck.py',
                    '--deck', str(bad), '--out', str(bad.with_suffix('.pptx'))], capture_output=True, text=True)
print(r.returncode, r.stderr.strip())
assert r.returncode == 2 and '页数不符' in r.stderr
PY
```

Expected: `2 ERROR: 页数不符…`.

- [ ] **Step 4: Export and inspect previews**

Run preview (Task 3 command). Then view `logs/deck-studio/preview/sheet-1.png` and `sheet-2.png`. Check: no overlapping text, no clipped titles, chart/KPI alignment, no stale placeholder, photos preserved.

- [ ] **Step 5: Verify bundled skill discovery**

Run: `JAVA_HOME="D:/Tools/Java/jdk-21" mvn -pl aiworker-server -Dtest=BundledSkillSyncerTest,BuiltinSkillSeedServiceTest test`
Expected: BUILD SUCCESS. If a count assertion fails because a new bundled skill exists, update the expected count in the test with a comment naming `deck-studio`.

- [ ] **Step 6: Record the handoff**

Report: template size, sample size, page count, preview result, Java test result, and the two manual steps the user must do (create the PPT 设计师 employee; bind skill + three tools). Do not commit.
---

## 追加变更（2026-11-26）：文字容量几何校验

**背景**：周报 deck 各字段都在 LIMITS 之内，预览仍出现标题折行、页眉被页面裁掉。根因是限额表按字符数拍脑袋，而模板框按真实字号/框宽只能放 5–7 个汉字；模型只是忠实遵守了过宽的限额。

**改动**：
- 新增 `scripts/fit_text.py`：用 Source Han Sans CN 的真实字体度量（Pillow `getlength`）折行，逐框计算「每行几个汉字 × 可容几行」；`wrap="none"` 的框改为按单行宽度 + 页面边界判断（居中框按两侧对称扩张，左对齐框按右侧剩余宽度）。
- `build_deck.py` 的 `checked_text` 调几何校验；`LIMITS` 从字符数改为**汉字宽度预算**（英文按 0.6 计），与几何校验同一把尺；错误信息带「每行约 N 个汉字，请缩到 M 字以内」或「会从 x=… 画到 … 被页面裁掉」。
- 槽位标签从 `items[2]`（1 基）改为 `第2项.title`，避免与 JSON 数组下标混淆。
- SKILL.md 限额表换成实测容量（封面 10、目录 5、卡片标题 6、页眉 themes4 4、结尾 4 等）。
- 回归测试 11 项：封面/目录/卡片标题/页眉/副标的超限拒绝，以及中英混排（`仅ROHS必传`）不被误杀。

**验收**：`data/workspace/decks/weekly-report-20261123-1126.json` 原样构建被拦在封面标题；按报错逐项缩短后 10 页全部通过，预览无折行、无裁切。
