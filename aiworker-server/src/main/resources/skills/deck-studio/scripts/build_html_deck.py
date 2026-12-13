#!/usr/bin/env python3
"""Build a native editable PPTX from the HTML deck manifest."""
from __future__ import annotations

import argparse
import base64
import io
import json
import math
import os
import re
import sys
from pathlib import Path
from urllib.parse import urlparse
from urllib.request import url2pathname

from PIL import Image, UnidentifiedImageError
from pptx import Presentation
from pptx.chart.data import CategoryChartData
from pptx.dml.color import RGBColor
from pptx.enum.chart import XL_CHART_TYPE, XL_LEGEND_POSITION
from pptx.enum.shapes import MSO_CONNECTOR, MSO_SHAPE
from pptx.enum.text import MSO_ANCHOR, PP_ALIGN
from pptx.oxml.ns import qn
from pptx.oxml.xmlchemy import OxmlElement
from pptx.util import Inches, Pt

for _stream in (sys.stdout, sys.stderr):
    if hasattr(_stream, "reconfigure"):
        _stream.reconfigure(encoding="utf-8")

MIN_PAGES, MAX_PAGES = 3, 40
MAX_BYTES = 20 * 1024 * 1024
PX_PER_INCH = 96.0
CHART_TYPES = {
    "column": XL_CHART_TYPE.COLUMN_CLUSTERED,
    "bar": XL_CHART_TYPE.BAR_CLUSTERED,
    "line": XL_CHART_TYPE.LINE_MARKERS,
    "area": XL_CHART_TYPE.AREA,
    "pie": XL_CHART_TYPE.PIE,
    "doughnut": XL_CHART_TYPE.DOUGHNUT,
}
PALETTE = ("3F7CB8", "6E97BF", "9DBBD8", "C6D8E8", "2B5C8A", "6F7F92")
ALIGN = {"left": PP_ALIGN.LEFT, "center": PP_ALIGN.CENTER, "right": PP_ALIGN.RIGHT}
ANCHOR = {"top": MSO_ANCHOR.TOP, "middle": MSO_ANCHOR.MIDDLE, "bottom": MSO_ANCHOR.BOTTOM}
LEFTOVERS = ("Lorem ipsum", "汇报人：xxx", "LOGO", "项目A销量")
# PowerPoint 内置「无样式、无网格」表格样式，避免默认的蓝白条纹抢掉版式克制感。
NO_TABLE_STYLE = "{2D5ABB26-0587-4C30-8999-92F81FD0307C}"
CHART_FONT = "Microsoft YaHei"
CHART_TEXT = "#6F7F92"
CHART_GRID = "#E3E9F1"
CHART_AXIS = "#D3DEEA"


class HtmlDeckError(Exception):
    pass


def fail(message: str) -> None:
    raise HtmlDeckError(message)


def px(value: float) -> float:
    return float(value) / PX_PER_INCH


def color(value: str | None, default: str = "FFFFFF") -> RGBColor:
    raw = (value or default).strip()
    if re.fullmatch(r"#[0-9a-fA-F]{3}", raw):
        raw = "#" + "".join(char * 2 for char in raw[1:])
    if re.fullmatch(r"#[0-9a-fA-F]{8}", raw):
        raw = raw[:7]
    match = re.fullmatch(r"#([0-9a-fA-F]{6})", raw)
    if not match:
        match = re.fullmatch(r"rgba?\(\s*(\d+)\s*,\s*(\d+)\s*,\s*(\d+)(?:\s*,\s*[\d.]+)?\s*\)", raw)
        if match:
            channels = [min(255, int(part)) for part in match.groups()]
            return RGBColor(*channels)
        fail(f"非法颜色：{value!r}")
    return RGBColor.from_string(match.group(1))


def alpha_of(value: str | None) -> float:
    """rgba(...)/#RRGGBBAA 的 alpha，其余情况视为不透明。"""
    raw = (value or "").strip()
    match = re.fullmatch(r"rgba\(\s*[\d.]+\s*,\s*[\d.]+\s*,\s*[\d.]+\s*,\s*([\d.]+)\s*\)", raw)
    if match:
        return max(0.0, min(1.0, float(match.group(1))))
    match = re.fullmatch(r"#([0-9a-fA-F]{8})", raw)
    if match:
        return max(0.0, min(1.0, int(match.group(1)[6:], 16) / 255))
    return 1.0


def add_solid_alpha(fill, alpha: float) -> None:
    """给实色填充写入 <a:alpha>，让半透明遮罩在 PowerPoint 里保持透明。"""
    if alpha >= 0.999:
        return
    solid = fill._xPr.find(qn("a:solidFill"))
    if solid is None:
        return
    srgb = solid.find(qn("a:srgbClr"))
    if srgb is None:
        return
    for existing in srgb.findall(qn("a:alpha")):
        srgb.remove(existing)
    node = OxmlElement("a:alpha")
    node.set("val", str(int(round(max(0.0, min(1.0, alpha)) * 100000))))
    srgb.append(node)


def apply_gradient(fill, spec: dict) -> None:
    """把 CSS linear-gradient 换算成 PowerPoint 双色标线性渐变。"""
    stops = spec["stops"]
    fill.gradient()
    gradient_stops = fill.gradient_stops
    for target, stop in ((gradient_stops[0], stops[0]), (gradient_stops[-1], stops[-1])):
        target.color.rgb = color(stop.get("color"))
        target.position = max(0.0, min(1.0, float(stop.get("position", 0)) / 100))
    # CSS 角度：0deg 朝上、90deg 朝右；PowerPoint 角度：0 为从左到右，顺时针递增。
    fill.gradient_angle = (float(spec.get("angle", 180)) - 90) % 360


def apply_shadow(shape, spec: dict) -> None:
    """把 CSS box-shadow 写成 PowerPoint 外阴影（effectLst/outerShdw）。"""
    try:
        dx = float(spec.get("dx") or 0)
        dy = float(spec.get("dy") or 0)
        blur = max(0.0, float(spec.get("blur") or 0))
        alpha = max(0.0, min(1.0, float(spec.get("alpha", 1))))
    except (TypeError, ValueError):
        fail(f"阴影参数必须是数字：{spec!r}")
    dist = math.hypot(dx, dy)
    angle = math.degrees(math.atan2(dy, dx)) % 360 if dist else 0.0
    sp_pr = shape._element.spPr
    effect = sp_pr.find(qn("a:effectLst"))
    if effect is None:
        effect = OxmlElement("a:effectLst")
        ext = sp_pr.find(qn("a:extLst"))
        if ext is not None:
            ext.addprevious(effect)
        else:
            sp_pr.append(effect)
    for existing in effect.findall(qn("a:outerShdw")):
        effect.remove(existing)
    outer = OxmlElement("a:outerShdw")
    outer.set("blurRad", str(int(round(px(blur) * 914400))))
    outer.set("dist", str(int(round(px(dist) * 914400))))
    outer.set("dir", str(int(round(angle * 60000))))
    outer.set("algn", "tl")
    outer.set("rotWithShape", "0")
    shade = OxmlElement("a:srgbClr")
    shade.set("val", str(color(spec.get("color"), "0F172A")))
    tint = OxmlElement("a:alpha")
    tint.set("val", str(int(round(alpha * 100000))))
    shade.append(tint)
    outer.append(shade)
    effect.append(outer)


def transparent(value: str | None) -> bool:
    return not value or bool(re.fullmatch(r"rgba\(\s*0\s*,\s*0\s*,\s*0\s*,\s*0\s*\)", value.strip()))


def number(value, where: str, minimum: float | None = None) -> float:
    try:
        result = float(value)
    except (TypeError, ValueError):
        fail(f"{where} 必须是数字，当前为：{value!r}")
    if minimum is not None and result < minimum:
        fail(f"{where} 不能小于 {minimum}，当前为：{result}")
    return result


def normalized_color(value: str | None, default: str = "FFFFFF") -> str:
    return str(color(value, default))


def slide_coverage(slide: dict) -> float:
    """按 20px 网格采样估算页面被内容覆盖的比例，用于留白门禁。

    覆盖整页的元素（面积 ≥95% 画布）视为底图/底色，不计入覆盖率。
    """
    width, height = 1280.0, 720.0
    canvas = width * height
    blocks = [element for element in slide["elements"]
              if float(element["width"]) * float(element["height"]) < canvas * 0.95]
    if not blocks:
        return 0.0
    step = 20
    total = covered = 0
    y = step / 2
    while y < height:
        x = step / 2
        while x < width:
            total += 1
            if any(float(element["x"]) <= x <= float(element["x"]) + float(element["width"])
                   and float(element["y"]) <= y <= float(element["y"]) + float(element["height"])
                   for element in blocks):
                covered += 1
            x += step
        y += step
    return covered / total if total else 0.0


def luminance(value: str | None) -> float:
    raw = str(color(value))
    red, green, blue = (int(raw[index:index + 2], 16) for index in (0, 2, 4))
    return (0.299 * red + 0.587 * green + 0.114 * blue) / 255


def is_dark_page(slide: dict) -> bool:
    """封面与章节页用深色渐变；整页最亮色标仍低于 0.45 才算深色页。"""
    gradient = slide.get("backgroundGradient")
    if gradient:
        return max(luminance(stop.get("color")) for stop in gradient["stops"]) < 0.45
    if transparent(slide.get("backgroundColor")):
        return False
    return luminance(slide["backgroundColor"]) < 0.45


def visual_quality(data: dict) -> dict:
    """度量版面层级、留白与节奏；结构合法但视觉平庸的稿子在这里被拦下。"""
    slides = data["slides"]
    colors: set[str] = set()
    sizes_all: set[int] = set()
    layouts: set[tuple[str, ...]] = set()
    image_pages = chart_pages = table_pages = gradient_pages = 0
    dark_pages = card_pages = 0
    focus_pages = hierarchy_pages = 0
    overfull: list[int] = []
    crowded: list[int] = []
    coverages: list[float] = []
    same_runs: list[int] = []
    previous_key: str | None = None
    run_length = 0
    for slide in slides:
        page = slide["index"]
        gradient = slide.get("backgroundGradient")
        if gradient:
            background_key = "gradient"
        elif transparent(slide.get("backgroundColor")):
            background_key = "transparent"
        else:
            background_key = normalized_color(slide["backgroundColor"])
        if background_key == previous_key:
            run_length += 1
        else:
            previous_key = background_key
            run_length = 1
        if run_length == 3:
            same_runs.append(page - 2)
        page_colors: set[str] = set()
        if background_key.startswith("#"):
            page_colors.add(background_key)
        for stop in (gradient or {}).get("stops", []):
            page_colors.add(normalized_color(stop.get("color")))
        elements = slide["elements"]
        image_pages += any(element["type"] == "image" for element in elements)
        chart_pages += any(element["type"] == "chart" for element in elements)
        table_pages += any(element["type"] == "table" for element in elements)
        if gradient or any(element.get("fillGradient") for element in elements):
            gradient_pages += 1
        dark = is_dark_page(slide)
        if dark:
            dark_pages += 1
        carded = sum(1 for element in elements
                     if element["type"] == "rect" and float(element.get("radius") or 0) >= 8) >= 2
        if carded:
            card_pages += 1
        # 版式节奏用「结构指纹」判断：图表页、表格页、图片页、深色页、卡片页、横条页各算一类。
        layouts.add((
            any(element["type"] == "chart" for element in elements),
            any(element["type"] == "table" for element in elements),
            any(element["type"] == "image" for element in elements),
            dark,
            carded,
            any(element["type"] == "rect" and float(element["width"]) >= 1000
                and 80 <= float(element["height"]) <= 280 for element in elements),
        ))
        sizes = sorted({round(float(element["fontSize"])) for element in elements if element["type"] == "text"})
        sizes_all.update(sizes)
        if sizes and max(sizes) >= 26:
            focus_pages += 1
        if len(sizes) >= 2:
            hierarchy_pages += 1
        if len(elements) > 30:
            crowded.append(page)
        coverage = slide_coverage(slide)
        coverages.append(coverage)
        if coverage > 0.90:
            overfull.append(page)
        for element in elements:
            for stop in (element.get("fillGradient") or {}).get("stops", []):
                page_colors.add(normalized_color(stop.get("color")))
            for key in ("fillColor", "borderColor", "color"):
                value = element.get(key)
                if value and not transparent(value):
                    page_colors.add(normalized_color(value))
            for row in element.get("rows") or []:
                for cell in row:
                    for key in ("color", "backgroundColor"):
                        value = cell.get(key)
                        if value and not transparent(value):
                            page_colors.add(normalized_color(value))
        colors.update(page_colors)
    return {
        "slides": len(slides), "imagePages": image_pages, "chartPages": chart_pages,
        "tablePages": table_pages, "evidencePages": sum(1 for slide in slides
                                                        if any(element["type"] in {"chart", "table"}
                                                               for element in slide["elements"])),
        "gradientPages": gradient_pages, "darkPages": dark_pages, "cardPages": card_pages,
        "focusPages": focus_pages, "hierarchyPages": hierarchy_pages,
        "overfullPages": overfull, "crowdedPages": crowded, "uniqueColors": len(colors),
        "fontSizes": len(sizes_all), "layoutTypes": len(layouts),
        "avgCoverage": round(sum(coverages) / len(coverages), 3) if coverages else 0.0,
        "sameBackgroundRuns": same_runs,
    }


def validate_visual_quality(metrics: dict) -> None:
    count = metrics["slides"]
    average = metrics["avgCoverage"]
    reason = None
    if metrics["focusPages"] < count:
        reason = f"{count - metrics['focusPages']} 页缺少 ≥26px 的视觉焦点（大标题或大数字）"
    elif metrics["hierarchyPages"] < count:
        reason = f"{count - metrics['hierarchyPages']} 页只有单一字号，缺少标题/正文层级"
    elif metrics["overfullPages"]:
        reason = f"第 {metrics['overfullPages']} 页覆盖率超过 90%，留白不足"
    elif average > 0.80:
        reason = f"全篇平均覆盖率 {average:.0%} 超过 80%，版面过满"
    elif metrics["crowdedPages"]:
        reason = f"第 {metrics['crowdedPages']} 页元素超过 30 个，堆砌感明显"
    elif metrics["uniqueColors"] < 4:
        reason = f"全篇仅 {metrics['uniqueColors']} 种颜色，至少需要 4 色层级"
    elif metrics["fontSizes"] < 4:
        reason = f"全篇仅 {metrics['fontSizes']} 档字号，至少需要 4 档层级"
    elif metrics["layoutTypes"] < 3:
        reason = f"仅 {metrics['layoutTypes']} 种元素布局，至少需要 3 种版式节奏"
    elif metrics["sameBackgroundRuns"]:
        reason = f"第 {metrics['sameBackgroundRuns']} 页起连续 3 页同底色；白 `#FFFFFF`、雾灰 `#F5F7FA` 与淡蓝 `#E9F2FB` 需要交替"
    elif not metrics["evidencePages"]:
        reason = "全篇没有图表或表格，缺少数据证据页"
    elif not metrics["gradientPages"]:
        reason = "全篇没有渐变或色块页，封面缺少视觉层次"
    if reason:
        fail(f"视觉质量验收不通过：{reason}；请调整版式层级与留白后重新渲染")


def image_scheme(src: str) -> str:
    # Windows drive letters are local paths, not URI schemes.
    if re.match(r"^[A-Za-z]:[\\/]", src):
        return ""
    return urlparse(src).scheme.lower()


def validate_gradient(spec, where: str) -> None:
    if spec is None:
        return
    if not isinstance(spec, dict):
        fail(f"{where} 渐变必须是对象")
    stops = spec.get("stops")
    if not isinstance(stops, list) or len(stops) != 2:
        fail(f"{where} 渐变只支持 2 个色标（起点/终点）")
    for stop in stops:
        color(stop.get("color"))
        number(stop.get("position", 0), f"{where} 渐变色标位置")
    number(spec.get("angle", 180), f"{where} 渐变角度")


def validate_manifest(data: dict) -> dict:
    if data.get("version") != 1:
        fail(f"manifest version 不支持：{data.get('version')!r}")
    if (data.get("width"), data.get("height")) != (1280, 720):
        fail(f"页面尺寸必须为 1280×720，当前为：{data.get('width')}×{data.get('height')}")
    slides = data.get("slides")
    if not isinstance(slides, list) or not slides:
        fail(f"页数不符：manifest 没有页面，目标 {data.get('pageTarget')!r}")
    target = data.get("pageTarget", len(slides))
    if len(slides) != target:
        fail(f"页数不符：manifest 有 {len(slides)} 页，目标 {target} 页")
    if not MIN_PAGES <= len(slides) <= MAX_PAGES:
        fail(f"页数必须为 {MIN_PAGES}–{MAX_PAGES}，当前为：{len(slides)}")
    for expected, slide in enumerate(slides, 1):
        if slide.get("index") != expected:
            fail(f"页码错误：第 {expected} 页的 index={slide.get('index')!r}")
        if not transparent(slide.get("backgroundColor")):
            color(slide["backgroundColor"])
        validate_gradient(slide.get("backgroundGradient"), f"第 {expected} 页背景")
        elements = slide.get("elements")
        if not isinstance(elements, list) or not elements:
            fail(f"第 {expected} 页没有可导出元素")
        for element in elements:
            where = f"第 {expected} 页元素 {element.get('id')!r}"
            kind = element.get("type")
            if kind not in {"text", "rect", "line", "image", "table", "chart"}:
                fail(f"{where} 类型不支持：{kind!r}")
            x = number(element.get("x"), f"{where} x", 0)
            y = number(element.get("y"), f"{where} y", 0)
            width = number(element.get("width"), f"{where} width", 0.01)
            height = number(element.get("height"), f"{where} height", 0.01)
            if x + width > 1280.5 or y + height > 720.5:
                fail(f"{where} 越界：x={x}, y={y}, width={width}, height={height}")
            if kind == "text":
                if not str(element.get("text") or "").strip():
                    fail(f"{where} 缺少文本")
                color(element.get("color"))
                number(element.get("fontSize"), f"{where} fontSize", 1)
                number(element.get("lineHeight"), f"{where} lineHeight", 1)
                if element.get("textAlign") not in ALIGN:
                    fail(f"{where} textAlign 不支持：{element.get('textAlign')!r}")
                if element.get("verticalAlign") not in {None, "top", "middle", "bottom"}:
                    fail(f"{where} verticalAlign 不支持：{element.get('verticalAlign')!r}")
            elif kind in {"rect", "line"}:
                if not transparent(element.get("fillColor")):
                    color(element["fillColor"])
                if element.get("borderColor"):
                    color(element["borderColor"])
                validate_gradient(element.get("fillGradient"), where)
                shadow = element.get("shadow")
                if shadow is not None:
                    if not isinstance(shadow, dict):
                        fail(f"{where} 阴影必须是对象")
                    number(shadow.get("dx", 0), f"{where} 阴影 dx")
                    number(shadow.get("dy", 0), f"{where} 阴影 dy")
                    number(shadow.get("blur", 0), f"{where} 阴影 blur", 0)
                    color(shadow.get("color"), "0F172A")
            elif kind == "image":
                src = str(element.get("src") or "")
                parsed = urlparse(src)
                scheme = image_scheme(src)
                if scheme in {"http", "https"} or src.startswith("//") or parsed.netloc:
                    fail(f"{where} 不允许远程图片：{src}")
                if scheme and scheme not in {"file", "data"}:
                    fail(f"{where} 图片协议不支持：{src}")
                if src.startswith("data:") and not re.match(r"data:image/(png|jpe?g);base64,", src, re.I):
                    fail(f"{where} data URI 不支持：仅允许 PNG/JPEG 栅格图片")
            elif kind == "table":
                rows = element.get("rows")
                if not isinstance(rows, list) or not rows or not isinstance(rows[0], list) or not rows[0]:
                    fail(f"{where} 表格不能为空")
                width_count = len(rows[0])
                for row in rows:
                    if len(row) != width_count:
                        fail(f"{where} 表格行列不一致：{len(row)} != {width_count}")
                    for cell in row:
                        color(cell.get("color"), "26364D")
                        if cell.get("backgroundColor") and not transparent(cell["backgroundColor"]):
                            color(cell["backgroundColor"])
                        number(cell.get("fontSize"), f"{where} 表格字号", 1)
                column_widths = element.get("columnWidths")
                row_heights = element.get("rowHeights")
                if column_widths is not None and (not isinstance(column_widths, list) or len(column_widths) != width_count):
                    fail(f"{where} columnWidths 数量与表格列不一致")
                if row_heights is not None and (not isinstance(row_heights, list) or len(row_heights) != len(rows)):
                    fail(f"{where} rowHeights 数量与表格行不一致")
                for value in (column_widths or []) + (row_heights or []):
                    number(value, f"{where} 表格尺寸", 0.01)
            elif kind == "chart":
                chart = element.get("chart") or {}
                chart_type = chart.get("type")
                if chart_type not in CHART_TYPES:
                    fail(f"{where} 图表类型不支持：{chart_type!r}")
                for shade in chart.get("colors") or []:
                    color(shade)
                categories = chart.get("categories")
                series = chart.get("series")
                if not isinstance(categories, list) or not categories:
                    fail(f"{where} 图表 categories 不能为空")
                if not isinstance(series, list) or not series:
                    fail(f"{where} 图表 series 不能为空")
                if chart_type in {"pie", "doughnut"} and len(series) != 1:
                    fail(f"{where} 饼图只允许 1 组系列")
                for item in series:
                    values = item.get("values")
                    if not isinstance(values, list) or len(values) != len(categories):
                        fail(f"{where} 图表 {item.get('name')!r} 数值数量与分类不一致")
                    for value in values:
                        number(value, f"{where} 图表数值")
    metrics = visual_quality(data)
    validate_visual_quality(metrics)
    return metrics


def set_background(slide, spec: dict) -> None:
    fill = slide.background.fill
    gradient = spec.get("backgroundGradient")
    if gradient:
        apply_gradient(fill, gradient)
        return
    if transparent(spec.get("backgroundColor")):
        fill.background()
        return
    fill.solid()
    fill.fore_color.rgb = color(spec["backgroundColor"])
    add_solid_alpha(fill, float(spec.get("backgroundAlpha") or 1))


def add_text(slide, element: dict) -> None:
    box = slide.shapes.add_textbox(Inches(px(element["x"])), Inches(px(element["y"])),
                                   Inches(px(element["width"])), Inches(px(element["height"])))
    frame = box.text_frame
    frame.clear()
    frame.word_wrap = True
    frame.margin_left = frame.margin_right = frame.margin_top = frame.margin_bottom = 0
    frame.vertical_anchor = ANCHOR.get(element.get("verticalAlign") or "top", MSO_ANCHOR.TOP)
    lines = str(element["text"]).replace("\r\n", "\n").replace("\r", "\n").split("\n")
    for index, line in enumerate(lines):
        paragraph = frame.paragraphs[0] if index == 0 else frame.add_paragraph()
        paragraph.alignment = ALIGN[element["textAlign"]]
        paragraph.line_spacing = Pt(float(element["lineHeight"]) * 72 / PX_PER_INCH)
        paragraph.space_before = paragraph.space_after = Pt(0)
        run = paragraph.add_run()
        run.text = line
        run.font.name = element.get("fontFamily") or "Microsoft YaHei"
        run.font.size = Pt(float(element["fontSize"]) * 72 / PX_PER_INCH)
        run.font.bold = int(element.get("fontWeight") or 400) >= 600
        run.font.color.rgb = color(element.get("color"))


def add_rect(slide, element: dict) -> None:
    x, y = Inches(px(element["x"])), Inches(px(element["y"]))
    width, height = Inches(px(element["width"])), Inches(px(element["height"]))
    if element["type"] == "line" or min(element["width"], element["height"]) <= 4:
        line = slide.shapes.add_connector(MSO_CONNECTOR.STRAIGHT, x, y, x + width, y + height)
        line.line.color.rgb = color(element.get("fillColor"))
        line.line.width = Pt(max(1, min(element["width"], element["height"]) * 72 / PX_PER_INCH))
        return
    shape_type = MSO_SHAPE.ROUNDED_RECTANGLE if float(element.get("radius") or 0) > 2 else MSO_SHAPE.RECTANGLE
    shape = slide.shapes.add_shape(shape_type, x, y, width, height)
    if shape_type == MSO_SHAPE.ROUNDED_RECTANGLE:
        shape.adjustments[0] = min(0.5, float(element["radius"]) / min(element["width"], element["height"]))
    if element.get("fillGradient"):
        apply_gradient(shape.fill, element["fillGradient"])
    elif transparent(element.get("fillColor")):
        shape.fill.background()
    else:
        shape.fill.solid()
        shape.fill.fore_color.rgb = color(element.get("fillColor"))
        add_solid_alpha(shape.fill, float(element.get("fillAlpha") or 1))
    if element.get("borderColor"):
        shape.line.color.rgb = color(element["borderColor"])
        shape.line.width = Pt(max(0.5, float(element.get("borderWidth") or 1) * 72 / PX_PER_INCH))
    else:
        shape.line.fill.background()
    if element.get("shadow"):
        apply_shadow(shape, element["shadow"])


def raster_dimensions(blob: bytes, where: str) -> tuple[int, int]:
    try:
        with Image.open(io.BytesIO(blob)) as image:
            if image.format not in {"PNG", "JPEG", "GIF", "BMP", "WEBP"}:
                fail(f"{where} 不是有效栅格图片：{image.format}")
            image.verify()
        with Image.open(io.BytesIO(blob)) as image:
            width, height = image.size
    except (UnidentifiedImageError, OSError, SyntaxError) as exc:
        fail(f"{where} 不是有效栅格图片：{exc}")
    if width <= 0 or height <= 0:
        fail(f"{where} 不是有效栅格图片：自然尺寸为 {width}×{height}")
    return width, height


def image_bytes(element: dict, source_dir: Path, where: str = "图片") -> tuple[bytes, str]:
    src = str(element.get("src") or "")
    if src.startswith("data:"):
        match = re.fullmatch(r"data:image/(png|jpeg|jpg|gif|bmp|webp);base64,(.+)", src, re.S | re.I)
        if not match:
            fail(f"{where} data URI 不支持：{src[:60]}")
        try:
            blob = base64.b64decode(match.group(2), validate=True)
        except ValueError as exc:
            fail(f"{where} data URI 不是有效栅格图片：{exc}")
        raster_dimensions(blob, where)
        return blob, match.group(1).lower()
    parsed = urlparse(src)
    scheme = image_scheme(src)
    if scheme in {"http", "https"} or src.startswith("//") or parsed.netloc:
        fail(f"{where} 不允许远程图片：{src}")
    if scheme == "file":
        path = Path(url2pathname(parsed.path))
        if parsed.netloc:
            path = Path(f"//{parsed.netloc}{url2pathname(parsed.path)}")
    elif scheme:
        fail(f"{where} 图片协议不支持：{src}")
    else:
        path = Path(src)
        if not path.is_absolute():
            path = source_dir / path
    path = path.resolve()
    if not path.is_file():
        fail(f"{where} 图片不存在：{path}")
    blob = path.read_bytes()
    raster_dimensions(blob, where)
    return blob, path.suffix.lstrip(".")


def add_image(slide, element: dict, source_dir: Path, where: str) -> None:
    blob, _ = image_bytes(element, source_dir, where)
    with Image.open(io.BytesIO(blob)) as image:
        image_width, image_height = image.size
    frame_width, frame_height = float(element["width"]), float(element["height"])
    picture = slide.shapes.add_picture(io.BytesIO(blob), Inches(px(element["x"])), Inches(px(element["y"])),
                                       width=Inches(px(frame_width)), height=Inches(px(frame_height)))
    image_ratio = image_width / image_height
    frame_ratio = frame_width / frame_height
    if image_ratio > frame_ratio:
        crop = (1 - frame_ratio / image_ratio) / 2
        picture.crop_left = crop
        picture.crop_right = crop
    elif image_ratio < frame_ratio:
        crop = (1 - image_ratio / frame_ratio) / 2
        picture.crop_top = crop
        picture.crop_bottom = crop


def style_cell(cell, data: dict) -> None:
    cell.text = str(data.get("text") or "")
    cell.margin_left = cell.margin_right = Inches(0.10)
    cell.margin_top = cell.margin_bottom = Inches(0.05)
    cell.vertical_anchor = MSO_ANCHOR.MIDDLE
    if not transparent(data.get("backgroundColor")):
        cell.fill.solid()
        cell.fill.fore_color.rgb = color(data["backgroundColor"])
    else:
        cell.fill.background()
    for paragraph in cell.text_frame.paragraphs:
        paragraph.alignment = ALIGN.get(data.get("textAlign"), PP_ALIGN.LEFT)
        paragraph.space_before = paragraph.space_after = Pt(0)
        for run in paragraph.runs:
            run.font.name = "Microsoft YaHei"
            run.font.size = Pt(float(data.get("fontSize") or 18) * 72 / PX_PER_INCH)
            run.font.bold = bool(data.get("header")) or int(data.get("fontWeight") or 400) >= 600
            run.font.color.rgb = color(data.get("color"), "26364D")


def apply_table_style(shape) -> None:
    """切换为「无样式、无网格」，让单元格填充与字重成为唯一的视觉规则。"""
    tbl = shape._element.graphic.graphicData.tbl
    tbl_pr = tbl.tblPr
    tbl_pr.set("firstRow", "0")
    tbl_pr.set("bandRow", "0")
    style_id = tbl_pr.find(qn("a:tableStyleId"))
    if style_id is None:
        style_id = OxmlElement("a:tableStyleId")
        tbl_pr.append(style_id)
    style_id.text = NO_TABLE_STYLE


def add_table(slide, element: dict) -> None:
    rows = element["rows"]
    shape = slide.shapes.add_table(len(rows), len(rows[0]), Inches(px(element["x"])), Inches(px(element["y"])),
                                   Inches(px(element["width"])), Inches(px(element["height"])))
    apply_table_style(shape)
    table = shape.table
    column_widths = element.get("columnWidths") or [element["width"] / len(rows[0])] * len(rows[0])
    row_heights = element.get("rowHeights") or [element["height"] / len(rows)] * len(rows)
    for column, width in zip(table.columns, column_widths):
        column.width = Inches(px(width))
    for row, height in zip(table.rows, row_heights):
        row.height = Inches(px(height))
    for r, row in enumerate(rows):
        for c, data in enumerate(row):
            style_cell(table.cell(r, c), data)


def style_chart(chart, spec: dict) -> None:
    """统一图表字体、去掉外框、弱化网格线与坐标轴，让图表融入浅色版式。"""
    chart.font.name = CHART_FONT
    chart.font.size = Pt(11)
    chart.font.color.rgb = color(CHART_TEXT)
    if spec["type"] in {"pie", "doughnut"}:
        return
    value_axis = chart.value_axis
    value_axis.has_major_gridlines = True
    value_axis.major_gridlines.format.line.color.rgb = color(CHART_GRID)
    value_axis.major_gridlines.format.line.width = Pt(0.75)
    value_axis.format.line.fill.background()
    value_axis.tick_labels.font.size = Pt(10)
    category_axis = chart.category_axis
    category_axis.format.line.color.rgb = color(CHART_AXIS)
    category_axis.format.line.width = Pt(0.75)
    category_axis.tick_labels.font.size = Pt(11)
    if spec["type"] in {"column", "bar"}:
        plot = chart.plots[0]
        plot.gap_width = 60
        if len(spec["series"]) > 1:
            plot.overlap = -12


def add_chart(slide, element: dict) -> None:
    spec = element["chart"]
    chart_data = CategoryChartData()
    chart_data.categories = [str(value) for value in spec["categories"]]
    for series in spec["series"]:
        chart_data.add_series(str(series.get("name") or "系列"), [float(value) for value in series["values"]])
    shape = slide.shapes.add_chart(CHART_TYPES[spec["type"]], Inches(px(element["x"])), Inches(px(element["y"])),
                                   Inches(px(element["width"])), Inches(px(element["height"])), chart_data)
    chart = shape.chart
    palette = [str(color(shade)) for shade in (spec.get("colors") or [])] or list(PALETTE)
    chart.has_legend = len(spec["series"]) > 1
    if chart.has_legend:
        chart.legend.position = XL_LEGEND_POSITION.BOTTOM
        chart.legend.include_in_layout = False
    chart.has_title = bool(spec.get("title"))
    if chart.has_title:
        chart.chart_title.text_frame.text = str(spec["title"])
    style_chart(chart, spec)
    for index, series in enumerate(chart.series):
        shade = palette[index % len(palette)]
        if spec["type"] in {"line", "area"}:
            series.format.line.color.rgb = RGBColor.from_string(shade)
            series.format.line.width = Pt(2.5)
        else:
            series.format.fill.solid()
            series.format.fill.fore_color.rgb = RGBColor.from_string(shade)
    if spec["type"] in {"pie", "doughnut"}:
        chart.plots[0].has_data_labels = True


def build(manifest_path: Path, out_path: Path) -> dict:
    # 用 abspath 而不是 resolve：映射盘（R:）的 resolve 会返回 UNC（\\host\share\...），
    # 与工作区根不一致，回传给 send_file 时会被判成越界。
    manifest_path = Path(os.path.abspath(manifest_path))
    out_path = Path(os.path.abspath(out_path))
    data = json.loads(manifest_path.read_text(encoding="utf-8"))
    metrics = validate_manifest(data)
    source_dir = Path(data.get("source") or manifest_path).resolve().parent
    prs = Presentation()
    prs.slide_width = Inches(1280 / PX_PER_INCH)
    prs.slide_height = Inches(720 / PX_PER_INCH)
    blank = prs.slide_layouts[6]
    for slide_spec in data["slides"]:
        slide = prs.slides.add_slide(blank)
        set_background(slide, slide_spec)
        for element in slide_spec["elements"]:
            kind = element["type"]
            where = f"第 {slide_spec['index']} 页元素 {element.get('id')!r}"
            if kind == "text":
                add_text(slide, element)
            elif kind in {"rect", "line"}:
                add_rect(slide, element)
            elif kind == "image":
                add_image(slide, element, source_dir, where)
            elif kind == "table":
                add_table(slide, element)
            elif kind == "chart":
                add_chart(slide, element)
        if slide_spec.get("notes"):
            slide.notes_slide.notes_text_frame.text = str(slide_spec["notes"])
    out_path.parent.mkdir(parents=True, exist_ok=True)
    prs.save(str(out_path))
    size = out_path.stat().st_size
    if size > MAX_BYTES:
        fail(f"输出 {size / 1048576:.1f} MB 超过 20 MB 上限，请减少或压缩配图")
    reopened = Presentation(str(out_path))
    leftovers = []
    for index, slide in enumerate(reopened.slides, 1):
        for shape in slide.shapes:
            if shape.has_text_frame:
                for marker in LEFTOVERS:
                    if marker in shape.text_frame.text:
                        leftovers.append(f"第{index}页残留「{marker}」")
    if leftovers:
        fail("；".join(leftovers))
    return {
        "ok": True,
        "output": str(out_path),
        "manifest": str(manifest_path),
        "slides": len(reopened.slides),
        "sizeMB": round(size / 1048576, 2),
        "visualQuality": metrics,
        "warnings": [],
    }


def main(argv=None) -> int:
    parser = argparse.ArgumentParser(description="Build editable PPTX from an HTML deck manifest")
    parser.add_argument("--manifest", required=True)
    parser.add_argument("--out", required=True)
    args = parser.parse_args(argv)
    try:
        summary = build(Path(args.manifest), Path(args.out))
    except (HtmlDeckError, OSError, ValueError, KeyError) as exc:
        print(f"ERROR: {exc}", file=sys.stderr)
        return 2
    print(json.dumps(summary, ensure_ascii=False))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
