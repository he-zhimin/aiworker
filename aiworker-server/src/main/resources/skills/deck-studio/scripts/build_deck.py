#!/usr/bin/env python3
"""Render deck.json into a polished PPTX using curated template pages."""
from __future__ import annotations

import argparse
import copy
import json
import math
import os
import re
import sys
import tempfile
from pathlib import Path

from PIL import Image
from pptx import Presentation
from pptx.chart.data import CategoryChartData
from pptx.dml.color import RGBColor
from pptx.enum.shapes import MSO_SHAPE, MSO_SHAPE_TYPE
from pptx.enum.text import MSO_ANCHOR, PP_ALIGN
from pptx.oxml.ns import qn
from pptx.oxml.xmlchemy import OxmlElement
from pptx.util import Inches, Pt

import fit_text

# The Java host decodes subprocess output as UTF-8; Windows consoles default to GBK.
for _stream in (sys.stdout, sys.stderr):
    if hasattr(_stream, "reconfigure"):
        _stream.reconfigure(encoding="utf-8")

SKILL_ROOT = Path(__file__).resolve().parent.parent
LAYOUTS_PATH = SKILL_ROOT / "references" / "layouts.json"
MIN_PAGES, MAX_PAGES = 6, 40
MAX_BYTES = 20 * 1024 * 1024
LEFTOVERS = (
    "Lorem ipsum", "汇报人：xxx", "项目A销量", "项目B销量", "项目C销量",
    "项目D销量", "项目E销量", "项目各月销量", "LOGO",
)
# Overflow is retried at these fractions of the template run size before the
# page is rejected. Text inside one field group (all four cards, all KPI
# values, ...) always shrinks by the same step to keep typography even.
FIT_STEPS = (1.0, 0.92, 0.84, 0.76)
LIMITS = {
    # Advisory widths in 汉字 units; a Latin letter costs about 0.6. Exceeding
    # one only adds a warning — the real gate is the measured geometry below.
    "cover.title": 12, "cover.year": 4, "cover.author": 8, "cover.logo": 6,
    "toc.title": 6, "toc.desc": 36,
    "points4.header": 6, "points4.subheader": 16,
    "points4.title": 7, "points4.sub": 12,
    "themes4.header": 4, "themes4.subheader": 16,
    "themes4.title": 7, "themes4.sub": 12,
    "section.number": 2, "section.title": 7, "section.subtitle": 20,
    "chart.title": 6, "chart.chartTitle": 12,
    "chart.kpiValue": 4, "chart.kpiLabel": 5,
    "ending.title": 4, "ending.subtitle": 22,
    "ending.author": 8, "ending.logo": 6,
    "bullets.title": 8, "bullets.number": 2,
    "bullets.itemTitle": 14, "bullets.itemDesc": 34,
    "table.title": 8, "table.header": 10, "table.cell": 22,
    "stats.title": 8, "stats.value": 8, "stats.label": 14,
    "stats.note": 26, "stats.footnote": 40,
}

_deck_dir = Path(".")
_warnings: list[str] = []


class DeckError(Exception):
    pass


def fail(message: str) -> None:
    raise DeckError(message)


def warn(message: str) -> None:
    _warnings.append(message)


def load_layouts() -> dict:
    return json.loads(LAYOUTS_PATH.read_text(encoding="utf-8"))


def resolve_page_target(meta: dict, slide_count: int | None = None) -> int:
    raw = meta.get("pageTarget")
    if raw in (None, ""):
        if slide_count is None:
            return MIN_PAGES
        if not MIN_PAGES <= slide_count <= MAX_PAGES:
            fail(f"共 {slide_count} 页，超出 {MIN_PAGES}–{MAX_PAGES} 页范围：请合并或拆分内容页")
        return slide_count
    try:
        value = int(raw)
    except (TypeError, ValueError):
        fail(f"meta.pageTarget 必须是整数，当前为：{raw!r}")
    if not MIN_PAGES <= value <= MAX_PAGES:
        fail(f"meta.pageTarget={value} 超出 {MIN_PAGES}–{MAX_PAGES} 页范围")
    return value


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
            result[f"name:{shape.name}"] = shape
            if shape.shape_type == MSO_SHAPE_TYPE.GROUP:
                walk(shape.shapes)

    walk(slide.shapes)
    return result


def need(index: dict, shape_id, where: str):
    if isinstance(shape_id, str):
        shape = index.get(f"name:{shape_id}")
    else:
        shape = index.get(int(shape_id))
    if shape is None:
        fail(f"{where}: 模板形状 {shape_id} 不存在")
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


def apply_size(shape, size_pt: float | None) -> None:
    if not size_pt:
        return
    for para in shape.text_frame.paragraphs:
        for run in para.runs:
            run.font.size = Pt(round(size_pt, 1))


def note_budget(where: str, slot: str, text: str, limit: int) -> None:
    if not limit or not text:
        return
    em = fit_text.text_width(text, 72.0)
    if em and em > limit + 1e-6:
        warn(f"{where} 的 {slot} 建议 ≤{limit} 汉字，当前约 {em:.1f}，已自动缩字号"
             f"（{text[:24]}）")


def fit_shapes(entries: list, where: str) -> None:
    """Write text into shapes, auto-shrinking each field group until it fits.

    ``entries`` are ``(shape, text, slot, group, limit[, base_pt])`` tuples.
    Slots that share a group always end up at the same size, so four cards or
    five KPI values stay typographically even even when only one of them is
    long. ``base_pt`` overrides the size carried by the template run, which the
    generated pages use to enlarge a slot before fitting.
    """
    prepared = []
    for entry in entries:
        shape, text, slot, group, limit = entry[:5]
        override = entry[5] if len(entry) > 5 else None
        set_text(shape, text)
        note_budget(where, slot, text, limit)
        base_pt = override or fit_text.first_run_size(shape.text_frame)
        prepared.append((shape, text, slot, group, base_pt))

    groups: dict[str, list] = {}
    for item in prepared:
        groups.setdefault(item[3], []).append(item)

    floor = FIT_STEPS[-1]
    for items in groups.values():
        problem = None
        for scale in FIT_STEPS:
            problems = []
            for shape, text, slot, _, base_pt in items:
                issue = fit_text.check_text_fits(
                    shape, text, where, slot,
                    size_pt=base_pt * scale if base_pt else None)
                if issue:
                    problems.append(issue)
            if not problems:
                for shape, _, _, _, base_pt in items:
                    apply_size(shape, base_pt * scale if base_pt else None)
                problem = None
                break
            problem = problems[0]
        if problem:
            fail(f"{problem}（已自动缩小到 {int(floor * 100)}% 字号仍放不下，"
                 "请删减内容或换版式）")


def fit_slots(index: dict, entries: list, where: str) -> None:
    shaped = [(need(index, shape_id, where), text, slot, group, limit)
              for shape_id, text, slot, group, limit in entries]
    fit_shapes(shaped, where)


def import_shape(slide, element, name: str, left: float | None, top: float | None,
                 width: float | None = None, height: float | None = None):
    """Copy a template shape element into ``slide``; ``None`` keeps its coords."""
    clone = copy.deepcopy(element)
    # Template shapes can carry tags/hyperlinks keyed to the source slide's
    # relationship ids; those rels do not exist on the new slide part and make
    # PowerPoint refuse to open the file.
    for node in list(clone.iter(qn("p:custDataLst"))):
        node.getparent().remove(node)
    for node in clone.iter():
        for attr in ("id", "embed", "link"):
            key = f"{{http://schemas.openxmlformats.org/officeDocument/2006/relationships}}{attr}"
            if key in node.attrib:
                del node.attrib[key]
    for node in list(clone.iter(qn("p:tags"))):
        node.getparent().remove(node)
    c_nv_pr = clone.find(f"{qn('p:nvSpPr')}/{qn('p:cNvPr')}")
    if c_nv_pr is not None:
        used = [int(shape.shape_id) for shape in slide.shapes]
        c_nv_pr.set("id", str(max(used + [1]) + 1))
        if name:
            c_nv_pr.set("name", name)
    xfrm = clone.find(f"{qn('p:spPr')}/{qn('a:xfrm')}")
    if xfrm is not None:
        off, ext = xfrm.find(qn("a:off")), xfrm.find(qn("a:ext"))
        if left is not None:
            off.set("x", str(int(Inches(left))))
        if top is not None:
            off.set("y", str(int(Inches(top))))
        if width is not None:
            ext.set("cx", str(int(Inches(width))))
        if height is not None:
            ext.set("cy", str(int(Inches(height))))
    slide.shapes._spTree.append(clone)
    return slide.shapes[-1]


_STYLES: dict = {}
_prs = None


def snapshot_styles(prs) -> None:
    """Freeze the template shapes the generated pages clone, before any filler
    writes into the pool slides (a filled slide may have been shrunk)."""
    _STYLES.clear()
    cards = shape_index(prs.slides[2])
    kpis = shape_index(prs.slides[24])
    for key, sid in {"circle": 259, "number": 271,
                     "cardTitle": 263, "cardSub": 264}.items():
        _STYLES[key] = copy.deepcopy(need(cards, sid, "模板")._element)
    for key, sid in {"header": 6, "accent": 9, "card": 55,
                     "value": 297, "label": 296}.items():
        _STYLES[key] = copy.deepcopy(need(kpis, sid, "模板")._element)
    _STYLES["decor"] = [copy.deepcopy(need(kpis, sid, "模板")._element)
                        for sid in range(274, 284)]


def new_content_slide(prs, where: str):
    """A blank slide carrying the template's header title, accent bar and the
    decorative top dots, so generated pages sit flush with curated ones."""
    slide = prs.slides.add_slide(prs.slide_layouts[0])
    for element in _STYLES["decor"]:
        import_shape(slide, element, "", None, None)
    import_shape(slide, _STYLES["header"], "ds-title", 0.87, 0.29)
    import_shape(slide, _STYLES["accent"], "ds-accent", 0.76, 0.37)
    return slide, shape_index(slide)["name:ds-title"]


def _left_align(shape) -> None:
    for para in shape.text_frame.paragraphs:
        para.alignment = PP_ALIGN.LEFT


def _override_color(shape, hex_color: str, alpha: int | None = None) -> None:
    for para in shape.text_frame.paragraphs:
        for run in para.runs:
            if alpha is None:
                run.font.color.rgb = RGBColor.from_string(hex_color)
                continue
            rpr = run._r.get_or_add_rPr()
            fill = rpr.find(qn("a:solidFill"))
            if fill is None:
                fill = OxmlElement("a:solidFill")
                rpr.append(fill)
            for child in list(fill):
                fill.remove(child)
            color = OxmlElement("a:srgbClr")
            color.set("val", hex_color)
            alpha_node = OxmlElement("a:alpha")
            alpha_node.set("val", str(int(alpha * 1000)))
            color.append(alpha_node)
            fill.append(color)


def _scheme_text(shape, name: str, bold: bool = False) -> None:
    """Recolor runs with a theme slot so they follow meta.accent recolors."""
    for para in shape.text_frame.paragraphs:
        for run in para.runs:
            run.font.bold = bold
            rpr = run._r.get_or_add_rPr()
            fill = rpr.find(qn("a:solidFill"))
            if fill is None:
                fill = OxmlElement("a:solidFill")
                rpr.append(fill)
            for child in list(fill):
                fill.remove(child)
            color = OxmlElement("a:schemeClr")
            color.set("val", name)
            fill.append(color)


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


def resolve_image(path: str, where: str) -> Path:
    candidate = Path(path)
    if not candidate.is_absolute():
        candidate = _deck_dir / candidate
    return candidate.resolve()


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
    fit_slots(index, [
        (slots["title"], require_text(item, "title", where), "title", "title", LIMITS["cover.title"]),
        (slots["year"], require_text(item, "year", where), "year", "meta", LIMITS["cover.year"]),
        (slots["author"], require_text(item, "author", where), "author", "meta", LIMITS["cover.author"]),
        (slots["logo"], item.get("logo") or meta.get("brand") or "", "logo", "logo", LIMITS["cover.logo"]),
    ], where)
    if item.get("image"):
        replace_picture(slide, need(index, slots["image"], where), resolve_image(item["image"], where), where)


def fill_toc(item, meta, slide, layout, index, where) -> None:
    entries = []
    for i, entry in enumerate(require_items(item, 4, where), 1):
        slot = layout["slots"]["items"][i - 1]
        entries.append((slot["title"], require_text(entry, "title", f"{where} 第{i}项"),
                        f"第{i}项.title", "title", LIMITS["toc.title"]))
        entries.append((slot["desc"], require_text(entry, "desc", f"{where} 第{i}项"),
                        f"第{i}项.desc", "desc", LIMITS["toc.desc"]))
    fit_slots(index, entries, where)


def fill_points4(item, meta, slide, layout, index, where) -> None:
    slots = layout["slots"]
    entries = [
        (slots["header"], item.get("header", "核心内容"), "header", "header", LIMITS["points4.header"]),
        (slots["subheader"], item.get("subheader", "KEY POINTS"), "subheader", "subheader",
         LIMITS["points4.subheader"]),
    ]
    for i, entry in enumerate(require_items(item, 4, where), 1):
        slot = slots["items"][i - 1]
        entries.append((slot["num"], entry.get("number") or f"{i:02d}", f"第{i}项.number", "num", 2))
        entries.append((slot["title"], require_text(entry, "title", f"{where} 第{i}项"),
                        f"第{i}项.title", "title", LIMITS["points4.title"]))
        entries.append((slot["sub"], entry.get("sub", ""), f"第{i}项.sub", "sub", LIMITS["points4.sub"]))
    fit_slots(index, entries, where)


def fill_themes4(item, meta, slide, layout, index, where) -> None:
    slots = layout["slots"]
    entries = [
        (slots["header"], item.get("header", "重点方向"), "header", "header", LIMITS["themes4.header"]),
        (slots["subheader"], item.get("subheader", "KEY THEMES"), "subheader", "subheader",
         LIMITS["themes4.subheader"]),
    ]
    for i, entry in enumerate(require_items(item, 4, where), 1):
        slot = slots["items"][i - 1]
        entries.append((slot["num"], entry.get("number") or f"{i:02d}", f"第{i}项.number", "num", 2))
        entries.append((slot["title"], require_text(entry, "title", f"{where} 第{i}项"),
                        f"第{i}项.title", "title", LIMITS["themes4.title"]))
        entries.append((slot["sub"], entry.get("sub", ""), f"第{i}项.sub", "sub", LIMITS["themes4.sub"]))
    fit_slots(index, entries, where)
    for i, entry in enumerate(item.get("items") or [], 1):
        if entry.get("image"):
            slot = slots["items"][i - 1]
            replace_picture(slide, need(index, slot["image"], where), resolve_image(entry["image"], where), where)


def fill_section(item, meta, slide, layout, index, where) -> None:
    slots = layout["slots"]
    fit_slots(index, [
        (slots["number"], require_text(item, "number", where), "number", "number", LIMITS["section.number"]),
        (slots["title"], require_text(item, "title", where), "title", "title", LIMITS["section.title"]),
        (slots["subtitle"], item.get("subtitle", ""), "subtitle", "subtitle", LIMITS["section.subtitle"]),
    ], where)


def fill_chart_page(item, meta, slide, layout, index, where) -> None:
    slots = layout["slots"]
    chart_spec = item.get("chart") or fail(f"{where} 缺少 chart")
    entries = [
        (slots["title"], require_text(item, "title", where), "title", "title", LIMITS["chart.title"]),
        (slots["chartTitle"], require_text(chart_spec, "title", f"{where} chart"), "chart.title",
         "chartTitle", LIMITS["chart.chartTitle"]),
    ]
    kpis = item.get("kpis") or []
    if len(kpis) != 5:
        fail(f"{where} 的 kpis 需要 5 项，当前 {len(kpis)} 项")
    for i, kpi in enumerate(kpis, 1):
        slot = slots["kpis"][i - 1]
        entries.append((slot["value"], require_text(kpi, "value", f"{where} KPI{i}"),
                        f"kpis[{i}].value", "kpiValue", LIMITS["chart.kpiValue"]))
        entries.append((slot["label"], require_text(kpi, "label", f"{where} KPI{i}"),
                        f"kpis[{i}].label", "kpiLabel", LIMITS["chart.kpiLabel"]))
    fit_slots(index, entries, where)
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
    fit_slots(index, [
        (slots["title"], require_text(item, "title", where), "title", "title", LIMITS["ending.title"]),
        (slots["subtitle"], item.get("subtitle", ""), "subtitle", "subtitle", LIMITS["ending.subtitle"]),
        (slots["author"], require_text(item, "author", where), "author", "meta", LIMITS["ending.author"]),
        (slots["logo"], item.get("logo") or meta.get("brand") or "", "logo", "logo", LIMITS["ending.logo"]),
    ], where)


def fill_bullets(item, meta, slide, layout, index, where) -> None:
    entries_raw = item.get("items") or []
    if len(entries_raw) not in (4, 6):
        fail(f"{where} 的 items 需要 4 或 6 项，当前 {len(entries_raw)} 项")
    title = need(index, "ds-title", where)
    top, bottom = 1.5, 6.8
    row_h = (bottom - top) / len(entries_raw)
    entries = [(title, require_text(item, "header", where), "title", "title",
                LIMITS["bullets.title"])]
    for i, entry in enumerate(entries_raw, 1):
        y = top + (i - 1) * row_h
        mid = y + row_h / 2
        import_shape(slide, _STYLES["circle"], f"ds-b{i}-bg", 0.9, mid - 0.3, 0.6, 0.6)
        num = import_shape(slide, _STYLES["number"], f"ds-b{i}-num",
                           0.9, mid - 0.28, 0.6, 0.5)
        num.text_frame.vertical_anchor = MSO_ANCHOR.MIDDLE
        _scheme_text(num, "accent1", bold=True)
        name = import_shape(slide, _STYLES["cardTitle"], f"ds-b{i}-title",
                            1.7, mid - 0.52, 10.5, 0.45)
        _left_align(name)
        desc = import_shape(slide, _STYLES["cardSub"], f"ds-b{i}-desc",
                            1.7, mid + 0.02, 10.5, 0.5)
        _left_align(desc)
        divider = slide.shapes.add_shape(
            MSO_SHAPE.RECTANGLE, Inches(0.9), Inches(y + row_h - 0.08),
            Inches(11.5), Inches(0.012))
        divider.fill.solid()
        divider.fill.fore_color.rgb = RGBColor(0xE7, 0xE6, 0xE6)
        divider.line.fill.background()
        entries.append((num, entry.get("number") or f"{i:02d}",
                        f"第{i}项.number", "num", LIMITS["bullets.number"], 20))
        entries.append((name, require_text(entry, "title", f"{where} 第{i}项"),
                        f"第{i}项.title", "itemTitle", LIMITS["bullets.itemTitle"]))
        entries.append((desc, entry.get("desc", ""), f"第{i}项.desc",
                        "itemDesc", LIMITS["bullets.itemDesc"]))
    fit_shapes(entries, where)


def fill_stats(item, meta, slide, layout, index, where) -> None:
    metrics = item.get("items") or []
    if not 3 <= len(metrics) <= 4:
        fail(f"{where} 的 items 需要 3–4 项，当前 {len(metrics)} 项")
    title = need(index, "ds-title", where)
    gap, card_h, top = 0.5, 3.4, 1.8
    card_w = (11.6 - gap * (len(metrics) - 1)) / len(metrics)
    entries = [(title, require_text(item, "header", where), "title", "title",
                LIMITS["stats.title"])]
    for i, metric in enumerate(metrics, 1):
        x = 0.87 + (i - 1) * (card_w + gap)
        import_shape(slide, _STYLES["card"], f"ds-s{i}-card", x, top, card_w, card_h)
        value_h, label_h, note_h, inner = 1.2, 0.5, 0.45, 0.15
        has_note = bool(metric.get("note"))
        block = value_h + inner + label_h + (inner + note_h if has_note else 0)
        y0 = top + max(0.35, (card_h - block) / 2)
        value = import_shape(slide, _STYLES["value"], f"ds-s{i}-value",
                             x + 0.15, y0, card_w - 0.3, value_h)
        value.text_frame.vertical_anchor = MSO_ANCHOR.MIDDLE
        label = import_shape(slide, _STYLES["label"], f"ds-s{i}-label",
                             x + 0.15, y0 + value_h + inner, card_w - 0.3, label_h)
        entries.append((value, require_text(metric, "value", f"{where} 指标{i}"),
                        f"指标{i}.value", "value", LIMITS["stats.value"], 40))
        entries.append((label, require_text(metric, "label", f"{where} 指标{i}"),
                        f"指标{i}.label", "label", LIMITS["stats.label"], 14))
        if has_note:
            note = import_shape(slide, _STYLES["label"], f"ds-s{i}-note",
                                x + 0.15, y0 + value_h + inner + label_h + inner,
                                card_w - 0.3, note_h)
            _override_color(note, "FFFFFF", alpha=70)
            entries.append((note, str(metric["note"]), f"指标{i}.note",
                            "note", LIMITS["stats.note"], 11))
    if item.get("footnote"):
        foot = import_shape(slide, _STYLES["label"], "ds-footnote",
                            0.87, 5.7, 11.6, 0.4)
        _left_align(foot)
        _override_color(foot, "808080")
        entries.append((foot, str(item["footnote"]), "footnote", "footnote",
                        LIMITS["stats.footnote"], 11))
    fit_shapes(entries, where)


def _scheme_fill(cell, name: str, lum: int | None = None) -> None:
    cell.fill.solid()
    solid = cell._tc.get_or_add_tcPr().find(qn("a:solidFill"))
    for child in list(solid):
        solid.remove(child)
    color = OxmlElement("a:schemeClr")
    color.set("val", name)
    if lum:
        mod, off = OxmlElement("a:lumMod"), OxmlElement("a:lumOff")
        mod.set("val", str(lum))
        off.set("val", str(100000 - lum))
        color.append(mod)
        color.append(off)
    solid.append(color)


def fill_table(item, meta, slide, layout, index, where) -> None:
    columns = [str(c) for c in (item.get("columns") or [])]
    rows = item.get("rows") or []
    if not 3 <= len(columns) <= 4:
        fail(f"{where} 的 columns 需要 3–4 列，当前 {len(columns)} 列")
    if not 1 <= len(rows) <= 8:
        fail(f"{where} 的 rows 需要 1–8 行数据，当前 {len(rows)} 行")
    for r, row in enumerate(rows, 1):
        if len(row) != len(columns):
            fail(f"{where} 第 {r} 行有 {len(row)} 个单元格，应与 columns 的 "
                 f"{len(columns)} 列一致")

    title = need(index, "ds-title", where)
    fit_shapes([(title, require_text(item, "header", where), "title", "title",
                 LIMITS["table.title"])], where)

    left, width = 0.87, 11.6
    header_h = 0.58
    body_h = min(0.85, 4.55 / len(rows))
    total_h = header_h + body_h * len(rows)
    top = 1.55 + max(0.0, (5.25 - total_h) / 2)
    col_w = width / len(columns)
    table = slide.shapes.add_table(
        1 + len(rows), len(columns), Inches(left), Inches(top), Inches(width),
        Inches(total_h)).table
    table.first_row = True
    table.horz_banding = False
    for c in range(len(columns)):
        table.columns[c].width = Inches(col_w)
    table.rows[0].height = Inches(header_h)
    for r in range(1, len(rows) + 1):
        table.rows[r].height = Inches(body_h)

    avail = col_w - 0.24
    header_lines = max(len(fit_text.wrap_lines(col, avail, 14, True)) for col in columns)
    max_header = max(1, int((header_h - 0.1) / (14 * 1.2 / 72)))
    if header_lines > max_header:
        fail(f"{where} 表头放不下：列名在 14pt、列宽 {avail:.2f}in 下要 "
             f"{header_lines} 行，只容 {max_header} 行；请缩短列名或减少列数")
    line_h = 12 * 1.2 / 72
    max_body = max(1, int((body_h - 0.1) / line_h))
    needed = header_h
    for r, row in enumerate(rows, 1):
        lines = 1
        for c, value in enumerate(row):
            text = "" if value is None else str(value)
            note_budget(where, f"第{r}行「{columns[c]}」列", text, LIMITS["table.cell"])
            cell_lines = max(1, len(fit_text.wrap_lines(text, avail, 12)))
            if cell_lines > max_body:
                fail(f"{where} 第 {r} 行「{columns[c]}」列放不下：「{text[:20]}」"
                     f"在 12pt、列宽 {avail:.2f}in 下要 {cell_lines} 行，单元格只容 "
                     f"{max_body} 行；请缩短或拆到下一行")
            lines = max(lines, cell_lines)
        needed += max(body_h, lines * line_h + 0.12)
    if needed > 5.1:
        fail(f"{where} 表格总高约 {needed:.1f}in，超出可用 5.1in：请减少行数"
             f"（当前 {len(rows)} 行）或缩短单元格文字")

    def write(cell, value, header: bool, band: bool) -> None:
        cell.text = "" if value is None else str(value)
        cell.vertical_anchor = MSO_ANCHOR.MIDDLE
        cell.margin_left = Inches(0.05 if header else 0.18)
        cell.margin_right = Inches(0.06)
        if header:
            _scheme_fill(cell, "accent1")
        elif band:
            _scheme_fill(cell, "accent2", lum=20000)
        else:
            cell.fill.solid()
            cell.fill.fore_color.rgb = RGBColor(0xFF, 0xFF, 0xFF)
        for para in cell.text_frame.paragraphs:
            para.alignment = PP_ALIGN.CENTER if header else PP_ALIGN.LEFT
            for run in para.runs:
                run.font.size = Pt(14 if header else 12)
                run.font.bold = header
                run.font.name = "思源黑体 CN Normal"
                run.font.color.rgb = RGBColor.from_string("FFFFFF" if header else "262626")

    for c, column in enumerate(columns):
        write(table.cell(0, c), column, True, False)
    for r, row in enumerate(rows, 1):
        for c, value in enumerate(row):
            write(table.cell(r, c), value, False, r % 2 == 0)


FILLERS = {
    "cover": fill_cover,
    "toc": fill_toc,
    "points4": fill_points4,
    "themes4": fill_themes4,
    "section": fill_section,
    "chart": fill_chart_page,
    "ending": fill_ending,
    "bullets": fill_bullets,
    "table": fill_table,
    "stats": fill_stats,
}


def pool_hint(archetypes: list, layouts: dict) -> str:
    free = []
    for name, cfg in layouts["archetypes"].items():
        if name in ("cover", "toc", "ending") or "slides" not in cfg:
            continue
        left = len(cfg["slides"]) - archetypes.count(name)
        if left > 0:
            free.append(f"{name}（还可 {left} 页）")
    return ("；仍有模板余量的版式：" + "、".join(free)) if free else ""


def validate_structure(slides: list, target: int, layouts: dict) -> None:
    archetypes = [str(s.get("archetype") or "") for s in slides]
    if len(slides) != target:
        delta = target - len(slides)
        action = (f"还差 {delta} 页，可补充要点页/表格页/数据页"
                  if delta > 0 else f"多了 {-delta} 页，请合并同主题卡片或删减附录页")
        fail(f"页数不符：deck.json 有 {len(slides)} 页，目标 {target} 页（{action}）。"
             f"封面/目录/章节页/结尾页都计入页数，不要靠注水补页。")
    if archetypes[0] != "cover":
        fail("第 1 页必须是 cover")
    if archetypes[-1] != "ending":
        fail("最后一页必须是 ending")
    for name in ("cover", "toc", "ending"):
        if archetypes.count(name) > 1:
            fail(f"archetype={name} 只能出现一次，当前出现 {archetypes.count(name)} 次")
    if archetypes.count("section") >= 2 and "toc" not in archetypes:
        fail("两个及以上 section 时必须包含 toc 目录页")

    for i in range(1, len(archetypes)):
        if archetypes[i] == archetypes[i - 1] and archetypes[i] in (
                "points4", "themes4", "chart", "bullets", "table", "stats"):
            warn(f"第 {i} 页与第 {i + 1} 页连续使用 {archetypes[i]}，建议互换顺序或换一种版式")
    content = {a for a in archetypes if a not in ("cover", "ending")}
    if len(slides) >= 8 and len(content) < 3:
        warn(f"全篇只用了 {len(content)} 种内容版式，建议至少混用 3 种以保持节奏")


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


def _mix(hex_color: str, other: tuple, ratio: float) -> str:
    rgb = tuple(int(hex_color[i:i + 2], 16) for i in (0, 2, 4))
    mixed = tuple(round(c + (o - c) * ratio) for c, o in zip(rgb, other))
    return "".join(f"{c:02X}" for c in mixed)


def apply_accent(prs, accent: str) -> str:
    """Recolor the template's navy theme slots from ``meta.accent``.

    Slide shapes reference accent1/2/6 as scheme colors, so editing the theme
    parts recolors cards, charts and rules in one pass while keeping the
    template's light/dark structure.
    """
    value = accent.strip().lstrip("#").upper()
    if not re.fullmatch(r"[0-9A-F]{6}", value):
        fail(f"meta.accent 需要 6 位十六进制颜色（如 #1F6FEB），当前为：{accent!r}")
    shades = {
        "accent1": value,
        "accent2": _mix(value, (255, 255, 255), 0.55),
        "accent6": _mix(value, (0, 0, 0), 0.2),
    }
    touched = 0
    for part in prs.part.package.iter_parts():
        if "/theme/theme" not in str(part.partname):
            continue
        xml = part.blob.decode("utf-8")
        for key, hex_value in shades.items():
            pattern = rf"(<a:{key}>.*?<a:srgbClr val=\")[0-9A-Fa-f]{{6}}(\")"
            xml, count = re.subn(pattern, lambda m: m.group(1) + hex_value + m.group(2),
                                 xml, count=1, flags=re.S)
            touched += count
        part._blob = xml.encode("utf-8")
    if not touched:
        fail("模板主题里没有找到 accent 颜色槽位，无法应用 meta.accent")
    return value


def build(deck_path: Path, out_path: Path, template_path: Path | None = None) -> dict:
    global _deck_dir
    _warnings.clear()
    deck_path = Path(deck_path).resolve()
    out_path = Path(out_path).resolve()
    spec = json.loads(deck_path.read_text(encoding="utf-8"))
    meta = spec.get("meta") or {}
    slides = spec.get("slides") or fail("deck.json 缺少 slides")
    target = resolve_page_target(meta, len(slides))
    layouts = load_layouts()
    validate_structure(slides, target, layouts)
    template = Path(template_path).resolve() if template_path else SKILL_ROOT / layouts["template"]
    if not template.is_file():
        fail(f"模板不存在：{template}")
    prs = Presentation(str(template))
    _deck_dir = deck_path.parent
    global _prs
    _prs = prs
    snapshot_styles(prs)

    chosen = []
    used = set()
    archetypes = [str(s.get("archetype") or "") for s in slides]
    for position, item in enumerate(slides, 1):
        archetype = str(item.get("archetype") or "")
        layout = layouts["archetypes"].get(archetype)
        if layout is None:
            fail(f"第 {position} 页不支持 archetype={archetype!r}，可选：{', '.join(layouts['archetypes'])}")
        where = f"第 {position} 页（{archetype}）"
        if layout.get("generated"):
            slide, _ = new_content_slide(prs, where)
        else:
            candidates = [n for n in layout["slides"] if n not in used]
            if not candidates:
                fail(f"第 {position} 页（{archetype}）超出模板池：该版式最多 {len(layout['slides'])} 页，"
                     f"请合并内容或换版式{pool_hint(archetypes, layouts)}")
            slide_no = candidates[0]
            used.add(slide_no)
            slide = prs.slides[slide_no - 1]
        chosen.append((item, layout, slide, where))

    ordered_ids = []
    for item, layout, slide, where in chosen:
        index = shape_index(slide)
        FILLERS[item["archetype"]](item, meta, slide, layout, index, where)
        ordered_ids.append(slide.slide_id)

    if meta.get("accent"):
        apply_accent(prs, str(meta["accent"]))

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
        "warnings": list(_warnings),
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