#!/usr/bin/env python3
"""Export PPTX slides to PNG and build contact sheets for visual review."""
from __future__ import annotations

import argparse
import json
import platform
import shutil
import subprocess
import sys
from pathlib import Path

from PIL import Image, ImageDraw

# The Java host decodes subprocess output as UTF-8; Windows consoles default to GBK.
for _stream in (sys.stdout, sys.stderr):
    if hasattr(_stream, "reconfigure"):
        _stream.reconfigure(encoding="utf-8")

SCRIPT_DIR = Path(__file__).resolve().parent


def export_png(pptx: Path, out_dir: Path) -> int:
    if platform.system() != "Windows":
        raise RuntimeError("PNG 预览需要 Windows + PowerPoint；PPTX 本身已生成，可跳过预览直接交付")
    powershell = shutil.which("powershell") or shutil.which("pwsh")
    if not powershell:
        raise RuntimeError("未找到 powershell，无法调用 PowerPoint 导出预览")
    out_dir.mkdir(parents=True, exist_ok=True)
    result = subprocess.run(
        [
            powershell,
            "-NoProfile",
            "-ExecutionPolicy",
            "Bypass",
            "-File",
            str(SCRIPT_DIR / "export_png.ps1"),
            "-Pptx",
            str(pptx),
            "-OutDir",
            str(out_dir),
        ],
        capture_output=True,
        text=True,
        timeout=300,
    )
    if result.returncode != 0:
        raise RuntimeError((result.stderr or result.stdout or "PowerPoint 导出失败").strip())
    return len(list(out_dir.glob("slide-*.png")))


def make_sheets(pngs: list, out_dir: Path, cols: int = 2, rows: int = 3) -> list:
    per_sheet = cols * rows
    sheets = []
    for start in range(0, len(pngs), per_sheet):
        chunk = pngs[start : start + per_sheet]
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