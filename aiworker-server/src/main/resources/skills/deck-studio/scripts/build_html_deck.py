#!/usr/bin/env python3
"""Build a native editable PPTX from the HTML deck manifest."""
from __future__ import annotations

import argparse
import base64
import io
import json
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
from pptx.util import Inches, Pt

for _stream in (sys.stdout, sys.stderr):
    if hasattr(_stream, "reconfigure"):
        _stream.reconfigure(encoding="utf-8")

MIN_PAGES, MAX_PAGES = 6, 40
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
PALETTE = ("4C81B7", "132D86", "A2B9CC", "6C8EBF", "8DA9C4", "345A9C")
ALIGN = {"left": PP_ALIGN.LEFT, "center": PP_ALIGN.CENTER, "right": PP_ALIGN.RIGHT}
LEFTOVERS = ("Lorem ipsum", "汇报人：xxx", "LOGO", "项目A销量")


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
    match = re.fullmatch(r"#([0-9a-fA-F]{6})", raw)
    if not match:
        match = re.fullmatch(r"rgba?\(\s*(\d+)\s*,\s*(\d+)\s*,\s*(\d+)(?:\s*,\s*[\d.]+)?\s*\)", raw)
        if match:
            channels = [min(255, int(part)) for part in match.groups()]
            return RGBColor(*channels)
        fail(f"非法颜色：{value!r}")
    return RGBColor.from_string(match.group(1))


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


def visual_quality(data: dict) -> dict:
    """Measure rendered-manifest variety; reject decks that are structurally valid but visually empty."""
    slides = data["slides"]
    colors: set[str] = set()
    image_pages = chart_pages = table_pages = dark_pages = rich_pages = 0
    layouts: set[tuple[str, ...]] = set()
    white_pages: list[int] = []
    consecutive_white: list[int] = []
    for slide in slides:
        page = slide["index"]
        background = None if transparent(slide.get("backgroundColor")) else normalized_color(slide["backgroundColor"])
        page_colors = {background} if background else set()
        elements = slide["elements"]
        kinds = tuple(sorted({element["type"] for element in elements}))
        layouts.add(kinds)
        has_image = any(element["type"] == "image" for element in elements)
        has_chart = any(element["type"] == "chart" for element in elements)
        has_table = any(element["type"] == "table" for element in elements)
        image_pages += has_image
        chart_pages += has_chart
        table_pages += has_table
        if background in {None, "FFFFFF"}:
            white_pages.append(page)
            if len(white_pages) > 1 and white_pages[-2] == page - 1:
                consecutive_white.append(page)
        for element in elements:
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
        def brightness(shade: str) -> int:
            return sum(int(shade[index:index + 2], 16) for index in (0, 2, 4))
        dark = bool(background and brightness(background) < 360)
        rich = dark or any(max(int(shade[i:i + 2], 16) for i in (0, 2, 4))
                           - min(int(shade[i:i + 2], 16) for i in (0, 2, 4)) >= 30
                           for shade in page_colors)
        dark_pages += dark
        rich_pages += rich
        colors.update(page_colors)
    return {
        "slides": len(slides), "imagePages": image_pages, "chartPages": chart_pages,
        "tablePages": table_pages, "darkPages": dark_pages, "whitePages": white_pages,
        "richColorPages": rich_pages, "uniqueColors": len(colors), "layoutTypes": len(layouts),
        "consecutiveWhitePages": consecutive_white,
    }


def validate_visual_quality(metrics: dict) -> None:
    count = metrics["slides"]
    minimum_images = max(2, (count + 2) // 3)
    minimum_rich = (count + 1) // 2
    reason = None
    if all(page in metrics["whitePages"] for page in range(1, count + 1)) and not (metrics["imagePages"] or metrics["chartPages"]):
        reason = "全白底且无图片/图表"
    elif metrics["consecutiveWhitePages"]:
        reason = f"存在连续白底：第 {metrics['consecutiveWhitePages']} 页"
    elif metrics["imagePages"] < minimum_images:
        reason = f"图片页 {metrics['imagePages']} 少于 {minimum_images}"
    elif metrics["darkPages"] < 1:
        reason = "缺少深色页，必须设置封面或章节页为深色品牌层次"
    elif metrics["uniqueColors"] < 4:
        reason = f"全篇仅 {metrics['uniqueColors']} 种颜色，至少需要一套 4 色以上的品牌层次"
    elif metrics["richColorPages"] < minimum_rich:
        reason = f"品牌色页 {metrics['richColorPages']} 少于 {minimum_rich}"
    elif metrics["layoutTypes"] < 3:
        reason = f"仅 {metrics['layoutTypes']} 种元素布局，至少需要 3 种视觉节奏"
    if reason:
        fail(f"视觉质量验收不通过：{reason}；请补本地配图、深色页和分层品牌色后重新渲染")


def image_scheme(src: str) -> str:
    # Windows drive letters are local paths, not URI schemes.
    if re.match(r"^[A-Za-z]:[\\/]", src):
        return ""
    return urlparse(src).scheme.lower()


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
            elif kind in {"rect", "line"}:
                if not transparent(element.get("fillColor")):
                    color(element["fillColor"])
                if element.get("borderColor"):
                    color(element["borderColor"])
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


def set_background(slide, value: str | None) -> None:
    fill = slide.background.fill
    if transparent(value):
        fill.background()
        return
    fill.solid()
    fill.fore_color.rgb = color(value)


def add_text(slide, element: dict) -> None:
    box = slide.shapes.add_textbox(Inches(px(element["x"])), Inches(px(element["y"])),
                                   Inches(px(element["width"])), Inches(px(element["height"])))
    frame = box.text_frame
    frame.clear()
    frame.word_wrap = True
    frame.margin_left = frame.margin_right = frame.margin_top = frame.margin_bottom = 0
    frame.vertical_anchor = MSO_ANCHOR.TOP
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
    if transparent(element.get("fillColor")):
        shape.fill.background()
    else:
        shape.fill.solid()
        shape.fill.fore_color.rgb = color(element.get("fillColor"))
    if element.get("borderColor"):
        shape.line.color.rgb = color(element["borderColor"])
        shape.line.width = Pt(max(0.5, float(element.get("borderWidth") or 1) * 72 / PX_PER_INCH))
    else:
        shape.line.fill.background()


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


def add_table(slide, element: dict) -> None:
    rows = element["rows"]
    shape = slide.shapes.add_table(len(rows), len(rows[0]), Inches(px(element["x"])), Inches(px(element["y"])),
                                   Inches(px(element["width"])), Inches(px(element["height"])))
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


def add_chart(slide, element: dict) -> None:
    spec = element["chart"]
    chart_data = CategoryChartData()
    chart_data.categories = [str(value) for value in spec["categories"]]
    for series in spec["series"]:
        chart_data.add_series(str(series.get("name") or "系列"), [float(value) for value in series["values"]])
    shape = slide.shapes.add_chart(CHART_TYPES[spec["type"]], Inches(px(element["x"])), Inches(px(element["y"])),
                                   Inches(px(element["width"])), Inches(px(element["height"])), chart_data)
    chart = shape.chart
    chart.has_legend = len(spec["series"]) > 1
    if chart.has_legend:
        chart.legend.position = XL_LEGEND_POSITION.BOTTOM
        chart.legend.include_in_layout = False
    chart.has_title = bool(spec.get("title"))
    if chart.has_title:
        chart.chart_title.text_frame.text = str(spec["title"])
    for index, series in enumerate(chart.series):
        shade = PALETTE[index % len(PALETTE)]
        if spec["type"] in {"line", "area"}:
            series.format.line.color.rgb = RGBColor.from_string(shade)
            series.format.line.width = Pt(2.5)
        else:
            series.format.fill.solid()
            series.format.fill.fore_color.rgb = RGBColor.from_string(shade)
    if spec["type"] in {"pie", "doughnut"}:
        chart.plots[0].has_data_labels = True


def build(manifest_path: Path, out_path: Path) -> dict:
    manifest_path = Path(manifest_path).resolve()
    out_path = Path(out_path).resolve()
    data = json.loads(manifest_path.read_text(encoding="utf-8"))
    metrics = validate_manifest(data)
    source_dir = Path(data.get("source") or manifest_path).resolve().parent
    prs = Presentation()
    prs.slide_width = Inches(1280 / PX_PER_INCH)
    prs.slide_height = Inches(720 / PX_PER_INCH)
    blank = prs.slide_layouts[6]
    for slide_spec in data["slides"]:
        slide = prs.slides.add_slide(blank)
        set_background(slide, slide_spec.get("backgroundColor"))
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
