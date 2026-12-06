"""Validate that a text actually fits its template shape.

Character-count limits cannot know how wide glyphs render. This module
measures the real font (Source Han Sans CN, what the template uses) at the
run's point size, simulates PowerPoint's wrapping inside the shape's usable
box, and reports the first slot that would overflow.
"""
from __future__ import annotations

import functools
import os
import re
from pathlib import Path

from PIL import ImageFont
from pptx.oxml.ns import qn

EMU_PER_INCH = 914400
DEFAULT_INSET = 91440          # 0.1in, DrawingML default
DEFAULT_INSET_TB = 45720       # 0.05in
HEIGHT_TOLERANCE = 0.03        # PowerPoint's own line box is a hair tighter
# Latin runs are allowed to sit a bit wider than CJK; a word wider than the
# box does not wrap at all in PowerPoint, it just spills out.
WORD = re.compile(r"[A-Za-z0-9_./%~+\-]+|.", re.S)

_FONT_DIR = Path(os.environ.get("WINDIR", r"C:\Windows")) / "Fonts"
_FONT_FILES = {
    False: ("SourceHanSansCN-Normal.ttf", "msyh.ttc", "Deng.ttf"),
    True: ("SourceHanSansCN-Bold.ttf", "msyhbd.ttc", "Dengb.ttf"),
}


@functools.lru_cache(maxsize=2)
def _font(bold: bool):
    for name in _FONT_FILES[bold]:
        candidate = _FONT_DIR / name
        if candidate.is_file():
            # 72px == 1in, so getlength()/72 is the width in em.
            return ImageFont.truetype(str(candidate), 72)
    return None


def _em(text: str, bold: bool) -> float | None:
    font = _font(bold)
    if font is None:
        return None
    return sum(font.getlength(ch) for ch in text) / 72.0


def text_width(text: str, size_pt: float, bold: bool = False) -> float | None:
    """Rendered width in inches, or None when no measuring font is installed."""
    em = _em(text, bold)
    return None if em is None else em * size_pt / 72.0


def line_height(size_pt: float, bold: bool = False) -> float | None:
    font = _font(bold)
    if font is None:
        return None
    ascent, descent = font.getmetrics()
    return (ascent + descent) / 72.0 * size_pt / 72.0


def _run_props(tf):
    for para in tf.paragraphs:
        for run in para.runs:
            if run.font.size:
                bold = run.font.bold
                return run.font.size.pt, bool(bold)
    return None, False


def first_run_size(tf) -> float | None:
    """Point size carried by the template's first sized run, or None."""
    size_pt, _ = _run_props(tf)
    return size_pt


def _paragraph_props(shape):
    p = shape.text_frame.paragraphs[0]._p
    pPr = p.find(qn("a:pPr"))
    indent = int(pPr.get("indent", 0)) / EMU_PER_INCH if pPr is not None else 0.0
    spacing = 1.0
    if pPr is not None:
        pct = pPr.find(qn("a:lnSpc") + "/" + qn("a:spcPct"))
        if pct is not None:
            spacing = int(pct.get("val")) / 100000.0
    return indent, spacing


def _wrap(paragraphs: list, size_pt: float, first_width: float, width: float,
          bold: bool) -> list:
    """Greedy wrap at PowerPoint's break opportunities.

    CJK characters break anywhere; Latin words only break at spaces. A unit
    wider than the line is left on its own (PowerPoint overflows instead of
    splitting the word), so it counts as one line rather than a failure.
    """
    lines = []
    for para in paragraphs:
        if not para:
            lines.append("")
            continue
        current = ""
        used = 0.0
        for unit in WORD.findall(para):
            uw = text_width(unit, size_pt, bold) or 0.0
            limit = first_width if not lines else width
            if current and used + uw > limit:
                lines.append(current)
                current, used = unit, uw
            else:
                current += unit
                used += uw
        lines.append(current)
    return lines


def wrap_lines(text: str, width_in: float, size_pt: float, bold: bool = False) -> list:
    """Greedy line count helper for boxes without a pptx shape (table cells)."""
    lines = []
    for para in text.split("\n"):
        if not para:
            lines.append("")
            continue
        current = ""
        used = 0.0
        for unit in WORD.findall(para):
            uw = text_width(unit, size_pt, bold) or 0.0
            if current and used + uw > width_in:
                lines.append(current)
                current, used = unit, uw
            else:
                current += unit
                used += uw
        lines.append(current)
    return lines


def _slide_size(shape) -> tuple[float, float]:
    try:
        pres = shape.part.presentation_part.presentation
        return pres.slide_width / EMU_PER_INCH, pres.slide_height / EMU_PER_INCH
    except Exception:
        return 13.333, 7.5


def _slide_bounds(shape) -> tuple[float, float, float, float]:
    """Box position in slide inches, folding in every ancestor group's scale."""
    x, y, w, h = shape.left, shape.top, shape.width, shape.height
    element = shape._element
    while True:
        parent = element.getparent()
        if parent is None or not parent.tag.endswith("}grpSp"):
            break
        xfrm = parent.find(qn("p:grpSpPr")).find(qn("a:xfrm"))
        off, ext = xfrm.find(qn("a:off")), xfrm.find(qn("a:ext"))
        ch_off, ch_ext = xfrm.find(qn("a:chOff")), xfrm.find(qn("a:chExt"))
        sx = int(ext.get("cx")) / int(ch_ext.get("cx"))
        sy = int(ext.get("cy")) / int(ch_ext.get("cy"))
        x = int(off.get("x")) + (x - int(ch_off.get("x"))) * sx
        w *= sx
        y = int(off.get("y")) + (y - int(ch_off.get("y"))) * sy
        h *= sy
        element = parent
    return x / EMU_PER_INCH, y / EMU_PER_INCH, w / EMU_PER_INCH, h / EMU_PER_INCH


def _algn(shape) -> str:
    paragraph = shape.text_frame.paragraphs[0]
    p_pr = paragraph._p.find(qn("a:pPr"))
    return (p_pr.get("algn") if p_pr is not None else None) or "l"


def _check_unwrapped(shape, text: str, where: str, slot: str, size_pt: float, bold: bool) -> str | None:
    """``wrap="none"`` never folds: it spills past the box and gets clipped."""
    text_in = text_width(text, size_pt, bold)
    if not text_in:
        return None
    x, _, box_w, _ = _slide_bounds(shape)
    slide_w, _ = _slide_size(shape)
    align = _algn(shape)
    if align == "ctr":
        left = x + box_w / 2 - text_in / 2
    elif align == "r":
        left = x + box_w - text_in
    else:
        left = x
    right = left + text_in
    if left >= -0.05 and right <= slide_w + 0.05:
        return None
    if align == "ctr":
        room = 2 * min(x + box_w / 2, slide_w - (x + box_w / 2))
    elif align == "r":
        room = x + box_w
    else:
        room = slide_w - x
    cap = max(1, int(room / (size_pt / 72.0)))
    return (f"{where} 的 {slot} 太宽：「{text[:24]}」在 {size_pt:g}pt 下单行宽 "
            f"{text_in:.2f}in，会从 x={left:.2f}in 画到 {right:.2f}in 被页面裁掉；"
            f"这个位置最多 {cap} 个汉字，请缩到 {cap} 字以内（当前 {len(text)} 字）")


def check_text_fits(shape, text: str, where: str, slot: str,
                    size_pt: float | None = None) -> str | None:
    """Return an error message when ``text`` cannot fit ``shape``, else None.

    ``size_pt`` overrides the run size read from the shape, so the auto-shrink
    loop can probe candidate sizes before applying them.
    """
    if not text or not text.strip() or not shape.has_text_frame:
        return None
    body = shape.text_frame._txBody.find(qn("a:bodyPr"))
    if body is None:
        return None
    run_pt, bold = _run_props(shape.text_frame)
    size_pt = size_pt or run_pt
    if body.get("wrap") == "none":
        return _check_unwrapped(shape, text, where, slot, size_pt, bold) if size_pt else None
    if shape._element.getparent().tag.endswith("}grpSp"):
        return None  # child coordinates; the box is not what we see
    if not size_pt:
        return None
    lh = line_height(size_pt, bold)
    if not lh:
        return None

    left = int(body.get("lIns", DEFAULT_INSET)) / EMU_PER_INCH
    right = int(body.get("rIns", DEFAULT_INSET)) / EMU_PER_INCH
    top = int(body.get("tIns", DEFAULT_INSET_TB)) / EMU_PER_INCH
    bottom = int(body.get("bIns", DEFAULT_INSET_TB)) / EMU_PER_INCH
    width = shape.width / EMU_PER_INCH - left - right
    height = shape.height / EMU_PER_INCH - top - bottom
    if width <= 0 or height <= 0:
        return None

    indent, spacing = _paragraph_props(shape)
    first_width = max(width - indent, 0.1)
    lines = _wrap(text.split("\n"), size_pt, first_width, width, bold)
    allowed = max(1, int((height + HEIGHT_TOLERANCE) / (lh * spacing)))
    per_line = max(1, int(first_width / (size_pt / 72.0)))

    if len(lines) > allowed:
        widest = max(lines, key=lambda line: text_width(line, size_pt, bold) or 0.0)
        return (f"{where} 的 {slot} 放不下：「{text[:24]}」在 {size_pt:g}pt、可用宽 "
                f"{width:.2f}in 下要 {len(lines)} 行（最宽一行「{widest[:16]}」），"
                f"形状只容 {allowed} 行；每行约 {per_line} 个汉字，"
                f"请缩到 {per_line * allowed} 字以内")
    return None