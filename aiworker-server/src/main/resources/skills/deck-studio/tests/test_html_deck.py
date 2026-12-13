import json
import sys
import tempfile
import unittest
from pathlib import Path

from PIL import Image
from pptx import Presentation
from pptx.enum.dml import MSO_FILL_TYPE
from pptx.enum.shapes import MSO_SHAPE_TYPE
from pptx.enum.text import MSO_ANCHOR
from pptx.oxml.ns import qn

SKILL = Path(__file__).resolve().parents[1]
sys.dont_write_bytecode = True
sys.path.insert(0, str(SKILL / "scripts"))
import build_html_deck  # noqa: E402


def text(value="可编辑文本", **overrides):
    item = {
        "id": "text-1", "type": "text", "x": 88, "y": 88,
        "width": 500, "height": 80, "text": value,
        "fontSize": 32, "fontWeight": 700, "color": "#16365C",
        "textAlign": "left", "lineHeight": 44, "fontFamily": "Microsoft YaHei",
    }
    item.update(overrides)
    return item


def gradient(angle=180):
    return {
        "angle": angle,
        "stops": [
            {"color": "#0F172A", "alpha": 1, "position": 0},
            {"color": "#312E81", "alpha": 1, "position": 100},
        ],
    }


def sample_png() -> Path:
    path = Path(tempfile.mkdtemp()) / "sample.png"
    Image.new("RGB", (800, 600), (214, 219, 226)).save(path)
    return path


def manifest(png: Path) -> dict:
    """6 页豆包/WorkBuddy 风格稿：深色封面、交替底色、圆角卡片、图表与表格证据页。"""
    backgrounds = ["gradient", "#FFFFFF", "#F5F7FB", "#FFFFFF", "#F5F7FB", "#FFFFFF"]
    slides = []
    for index, background in enumerate(backgrounds, 1):
        slide = {
            "index": index,
            "backgroundColor": None if background == "gradient" else background,
            "backgroundAlpha": 1,
            "backgroundGradient": gradient() if background == "gradient" else None,
            "notes": f"第{index}页备注",
            "elements": [
                text(f"第{index}页标题", id=f"text-{index}", fontSize=56 if index == 1 else 36,
                     height=96 if index == 1 else 52, lineHeight=68 if index == 1 else 44),
                text(f"第{index}页说明", id=f"sub-{index}", y=180, fontSize=20 if index == 1 else 16,
                     color="#344054", fontWeight=400, height=30, lineHeight=26),
            ],
        }
        slides.append(slide)
    slides[0]["elements"].extend([
        {
            "id": "cover-image", "type": "image", "x": 900, "y": 120,
            "width": 300, "height": 400, "src": str(png),
        },
        {
            "id": "cover-shape", "type": "rect", "x": 900, "y": 480,
            "width": 200, "height": 200, "fillColor": "#6366F1",
            "radius": 24, "borderColor": "#16365C", "borderWidth": 2,
            "shadow": {"dx": 0, "dy": 12, "blur": 32,
                       "color": "rgba(15,23,42,0.08)", "alpha": 0.08},
        },
    ])
    slides[1]["elements"].extend([
        {
            "id": "card-a", "type": "rect", "x": 88, "y": 300,
            "width": 420, "height": 180, "fillColor": "#FFFFFF",
            "radius": 20, "borderColor": "#E7EAF3", "borderWidth": 1,
        },
        {
            "id": "card-b", "type": "rect", "x": 540, "y": 300,
            "width": 420, "height": 180, "fillColor": "#FFFFFF",
            "radius": 20, "borderColor": "#E7EAF3", "borderWidth": 1,
        },
    ])
    slides[1]["elements"].append({
        "id": "rule", "type": "line", "x": 88, "y": 240,
        "width": 600, "height": 3, "fillColor": "#B08D57",
    })
    slides[2]["elements"].append({
        "id": "chart-1", "type": "chart", "x": 88, "y": 260,
        "width": 800, "height": 380,
        "chart": {
            "type": "column", "title": "季度交付",
            "categories": ["Q1", "Q2", "Q3"],
            "series": [
                {"name": "交付项目数", "values": [42, 58, 76]},
                {"name": "按期项目数", "values": [38, 55, 73]},
            ],
        },
    })
    slides[3]["elements"].append({
        "id": "table-1", "type": "table", "x": 88, "y": 260,
        "width": 900, "height": 300,
        "rows": [[
            {"text": "事项", "header": True, "backgroundColor": "#16365C",
             "color": "#FFFFFF", "fontSize": 18, "fontWeight": 700, "textAlign": "left"},
            {"text": "状态", "header": True, "backgroundColor": "#16365C",
             "color": "#FFFFFF", "fontSize": 18, "fontWeight": 700, "textAlign": "left"},
        ], [
            {"text": "交付看板", "header": False, "backgroundColor": "#FFFFFF",
             "color": "#344054", "fontSize": 16, "fontWeight": 400, "textAlign": "left"},
            {"text": "进行中", "header": False, "backgroundColor": "#F7F8FA",
             "color": "#344054", "fontSize": 16, "fontWeight": 400, "textAlign": "left"},
        ]],
    })
    slides[4]["elements"].append({
        "id": "image-1", "type": "image", "x": 640, "y": 200,
        "width": 480, "height": 360, "src": str(png),
    })
    slides[4]["elements"].append({
        "id": "accent-1", "type": "rect", "x": 88, "y": 600,
        "width": 420, "height": 56, "fillGradient": gradient(angle=90),
    })
    return {
        "version": 1, "width": 1280, "height": 720,
        "pageTarget": 6, "source": str(SKILL / "references" / "examples" / "report.html"),
        "slides": slides,
    }


class BuildHtmlDeckTest(unittest.TestCase):
    def setUp(self):
        self.png = sample_png()

    def build(self, data, out=None):
        root = Path(tempfile.mkdtemp())
        source = root / "manifest.json"
        source.write_text(json.dumps(data, ensure_ascii=False), encoding="utf-8")
        return build_html_deck.build(source, out or root / "deck.pptx")

    def test_builds_native_editable_objects(self):
        summary = self.build(manifest(self.png))
        self.assertEqual(summary["slides"], 6)
        prs = Presentation(summary["output"])
        self.assertEqual(len(prs.slides), 6)
        self.assertAlmostEqual(prs.slide_width / 914400, 13.333333, places=4)
        texts = "\n".join(shape.text for slide in prs.slides for shape in slide.shapes if shape.has_text_frame)
        self.assertIn("第1页标题", texts)
        self.assertIn("第6页标题", texts)
        self.assertTrue(any(shape.has_chart for shape in prs.slides[2].shapes))
        self.assertTrue(any(shape.has_table for shape in prs.slides[3].shapes))
        pictures = [shape for shape in prs.slides[4].shapes if shape.shape_type == MSO_SHAPE_TYPE.PICTURE]
        self.assertEqual(len(pictures), 1)
        self.assertEqual(prs.slides[0].notes_slide.notes_text_frame.text, "第1页备注")
        chart = next(shape.chart for shape in prs.slides[2].shapes if shape.has_chart)
        self.assertEqual(len(chart.series), 2)
        self.assertEqual(list(chart.series[0].values), [42.0, 58.0, 76.0])

    def test_gradient_fills_cover_and_shape(self):
        summary = self.build(manifest(self.png))
        prs = Presentation(summary["output"])
        background_fill = prs.slides[0].background.fill
        self.assertEqual(background_fill.type, MSO_FILL_TYPE.GRADIENT)
        self.assertEqual(background_fill.gradient_angle, 90)
        accent = next(shape for shape in prs.slides[4].shapes
                      if shape.shape_type == MSO_SHAPE_TYPE.AUTO_SHAPE
                      and shape.fill.type == MSO_FILL_TYPE.GRADIENT)
        self.assertAlmostEqual(accent.fill.gradient_angle, 0, places=4)

    def test_semi_transparent_fill_exports_alpha(self):
        data = manifest(self.png)
        data["slides"][1]["elements"].append({
            "id": "veil", "type": "rect", "x": 88, "y": 300,
            "width": 400, "height": 120, "fillColor": "#16365C", "fillAlpha": 0.5,
        })
        summary = self.build(data)
        prs = Presentation(summary["output"])
        veil = next(shape for shape in prs.slides[1].shapes
                    if shape.shape_type == MSO_SHAPE_TYPE.AUTO_SHAPE
                    and shape.fill._xPr.find(qn("a:solidFill")) is not None
                    and shape.fill._xPr.find(qn("a:solidFill")).find(qn("a:srgbClr")).find(qn("a:alpha")) is not None)
        solid = veil.fill._xPr.find(qn("a:solidFill"))
        alpha = solid.find(qn("a:srgbClr")).find(qn("a:alpha"))
        self.assertEqual(alpha.get("val"), "50000")

    def test_vertical_align_exports_anchor(self):
        data = manifest(self.png)
        data["slides"][2]["elements"][1]["verticalAlign"] = "middle"
        summary = self.build(data)
        prs = Presentation(summary["output"])
        box = next(shape for shape in prs.slides[2].shapes if shape.has_text_frame and shape.text == "第3页说明")
        self.assertEqual(box.text_frame.vertical_anchor, MSO_ANCHOR.MIDDLE)

    def test_rounded_rectangle_radius_is_applied(self):
        summary = self.build(manifest(self.png))
        prs = Presentation(summary["output"])
        rounded = next(shape for shape in prs.slides[0].shapes if shape.name.startswith("Rounded Rectangle"))
        self.assertAlmostEqual(rounded.adjustments[0], 0.12, places=4)

    def test_table_cells_and_text_styles_are_preserved(self):
        summary = self.build(manifest(self.png))
        prs = Presentation(summary["output"])
        table = next(shape.table for shape in prs.slides[3].shapes if shape.has_table)
        self.assertEqual(table.cell(1, 0).text, "交付看板")
        title = next(shape for shape in prs.slides[0].shapes if shape.has_text_frame and shape.text == "第1页标题")
        self.assertEqual(title.text_frame.paragraphs[0].runs[0].font.size.pt, 42)
        self.assertTrue(title.text_frame.paragraphs[0].runs[0].font.bold)

    def test_transparent_table_cell_does_not_become_black(self):
        data = manifest(self.png)
        data["slides"][3]["elements"][2]["rows"][1][0]["backgroundColor"] = "rgba(0, 0, 0, 0)"
        summary = self.build(data)
        prs = Presentation(summary["output"])
        table = next(shape.table for shape in prs.slides[3].shapes if shape.has_table)
        self.assertEqual(table.cell(1, 0).fill.type, MSO_FILL_TYPE.BACKGROUND)

    def test_chart_uses_custom_colors(self):
        data = manifest(self.png)
        data["slides"][2]["elements"][2]["chart"]["colors"] = ["#16365C", "#B08D57"]
        summary = self.build(data)
        prs = Presentation(summary["output"])
        chart = next(shape.chart for shape in prs.slides[2].shapes if shape.has_chart)
        self.assertEqual(str(chart.series[0].format.fill.fore_color.rgb), "16365C")

    def test_accepts_negative_chart_values(self):
        data = manifest(self.png)
        data["slides"][2]["elements"][2]["chart"]["series"][0]["values"] = [-4, 2, 8]
        summary = self.build(data)
        prs = Presentation(summary["output"])
        chart = next(shape.chart for shape in prs.slides[2].shapes if shape.has_chart)
        self.assertEqual(list(chart.series[0].values), [-4.0, 2.0, 8.0])

    def test_accepts_windows_file_uri_image(self):
        data = manifest(self.png)
        data["slides"][4]["elements"][2]["src"] = self.png.as_uri()
        summary = self.build(data)
        prs = Presentation(summary["output"])
        self.assertTrue(any(shape.shape_type == MSO_SHAPE_TYPE.PICTURE for shape in prs.slides[4].shapes))

    def test_table_dimensions_follow_manifest(self):
        data = manifest(self.png)
        data["slides"][3]["elements"][2]["columnWidths"] = [600, 300]
        data["slides"][3]["elements"][2]["rowHeights"] = [100, 200]
        summary = self.build(data)
        prs = Presentation(summary["output"])
        table = next(shape.table for shape in prs.slides[3].shapes if shape.has_table)
        self.assertAlmostEqual(table.columns[0].width / 914400, 600 / 96, places=4)
        self.assertAlmostEqual(table.rows[1].height / 914400, 200 / 96, places=4)

    def test_rejects_wrong_page_count(self):
        data = manifest(self.png)
        data["pageTarget"] = 8
        with self.assertRaisesRegex(build_html_deck.HtmlDeckError, "页数不符.*6.*8"):
            self.build(data)

    def test_rejects_out_of_bounds_element(self):
        data = manifest(self.png)
        data["slides"][0]["elements"][0]["x"] = 1270
        with self.assertRaisesRegex(build_html_deck.HtmlDeckError, "越界"):
            self.build(data)

    def test_rejects_remote_image(self):
        data = manifest(self.png)
        data["slides"][4]["elements"][2]["src"] = "https://example.com/image.png"
        with self.assertRaisesRegex(build_html_deck.HtmlDeckError, "远程图片"):
            self.build(data)

    def test_rejects_unsupported_chart_type(self):
        data = manifest(self.png)
        data["slides"][2]["elements"][2]["chart"]["type"] = "radar"
        with self.assertRaisesRegex(build_html_deck.HtmlDeckError, "图表类型"):
            self.build(data)

    def test_rejects_missing_image(self):
        data = manifest(self.png)
        data["slides"][4]["elements"][2]["src"] = "/missing/image.png"
        with self.assertRaisesRegex(build_html_deck.HtmlDeckError, "图片不存在"):
            self.build(data)

    def test_rejects_invalid_color(self):
        data = manifest(self.png)
        data["slides"][0]["elements"][0]["color"] = "not-a-color"
        with self.assertRaisesRegex(build_html_deck.HtmlDeckError, "颜色"):
            self.build(data)

    def test_rejects_invalid_gradient(self):
        data = manifest(self.png)
        data["slides"][0]["backgroundGradient"]["stops"] = data["slides"][0]["backgroundGradient"]["stops"][:1]
        with self.assertRaisesRegex(build_html_deck.HtmlDeckError, "渐变只支持 2 个色标"):
            self.build(data)

    def test_rejects_duplicate_slide_index(self):
        data = manifest(self.png)
        data["slides"][1]["index"] = 1
        with self.assertRaisesRegex(build_html_deck.HtmlDeckError, "页码"):
            self.build(data)

    def test_exports_box_shadow_as_outer_shadow(self):
        summary = self.build(manifest(self.png))
        prs = Presentation(summary["output"])
        shape = next(shape for shape in prs.slides[0].shapes
                     if shape.name.startswith("Rounded Rectangle"))
        shadow = shape._element.spPr.find(qn("a:effectLst")).find(qn("a:outerShdw"))
        self.assertEqual(shadow.get("blurRad"), str(int(round(32 / 96 * 914400))))
        self.assertEqual(shadow.get("dist"), str(int(round(12 / 96 * 914400))))
        self.assertEqual(shadow.get("dir"), str(90 * 60000))
        alpha = shadow.find(qn("a:srgbClr")).find(qn("a:alpha"))
        self.assertEqual(alpha.get("val"), "8000")

    def test_rejects_invalid_shadow_manifest(self):
        data = manifest(self.png)
        data["slides"][1]["elements"][2]["shadow"] = {"dx": "x"}
        with self.assertRaisesRegex(build_html_deck.HtmlDeckError, "阴影"):
            self.build(data)

    def test_reports_visual_quality_metrics(self):
        summary = self.build(manifest(self.png))
        metrics = summary["visualQuality"]
        self.assertEqual(metrics["slides"], 6)
        self.assertEqual(metrics["focusPages"], 6)
        self.assertEqual(metrics["hierarchyPages"], 6)
        self.assertGreaterEqual(metrics["gradientPages"], 2)
        self.assertGreaterEqual(metrics["darkPages"], 1)
        self.assertGreaterEqual(metrics["cardPages"], 1)
        self.assertGreaterEqual(metrics["evidencePages"], 2)
        self.assertGreaterEqual(metrics["uniqueColors"], 4)
        self.assertGreaterEqual(metrics["fontSizes"], 4)
        self.assertGreaterEqual(metrics["layoutTypes"], 3)
        self.assertEqual(metrics["sameBackgroundRuns"], [])
        self.assertLessEqual(metrics["avgCoverage"], 0.8)

    def test_rejects_three_consecutive_same_background(self):
        data = manifest(self.png)
        for slide in data["slides"][1:4]:
            slide["backgroundGradient"] = None
            slide["backgroundColor"] = "#FFFFFF"
        with self.assertRaisesRegex(build_html_deck.HtmlDeckError, "同底色"):
            self.build(data)

    def test_allows_deck_without_rounded_cards(self):
        data = manifest(self.png)
        for slide in data["slides"]:
            for element in slide["elements"]:
                if element["type"] == "rect":
                    element["radius"] = 0
        summary = self.build(data)
        self.assertEqual(summary["visualQuality"]["cardPages"], 0)
        self.assertTrue(summary["ok"])

    def test_rejects_deck_without_visual_focus(self):
        data = manifest(self.png)
        for slide in data["slides"]:
            for element in slide["elements"]:
                if element["type"] == "text":
                    element["fontSize"] = 18
                    element["lineHeight"] = 24
        with self.assertRaisesRegex(build_html_deck.HtmlDeckError, "视觉焦点"):
            self.build(data)

    def test_rejects_page_without_hierarchy(self):
        data = manifest(self.png)
        for element in data["slides"][2]["elements"]:
            if element["type"] == "text":
                element["fontSize"] = 36
                element["lineHeight"] = 46
        with self.assertRaisesRegex(build_html_deck.HtmlDeckError, "层级"):
            self.build(data)

    def test_rejects_overfull_page(self):
        data = manifest(self.png)
        data["slides"][5]["elements"].append({
            "id": "block", "type": "rect", "x": 10, "y": 15,
            "width": 1260, "height": 690, "fillColor": "#F7F8FA",
        })
        with self.assertRaisesRegex(build_html_deck.HtmlDeckError, "覆盖率"):
            self.build(data)

    def test_allows_alternating_white_and_fog_backgrounds(self):
        data = manifest(self.png)
        for index, slide in enumerate(data["slides"][1:], start=1):
            slide["backgroundGradient"] = None
            slide["backgroundColor"] = "#FFFFFF" if index % 2 else "#F7F8FA"
        summary = self.build(data)
        self.assertEqual(summary["slides"], 6)

    def test_rejects_deck_without_evidence_page(self):
        data = manifest(self.png)
        for slide in data["slides"]:
            slide["elements"] = [element for element in slide["elements"]
                                 if element["type"] not in {"chart", "table"}]
        with self.assertRaisesRegex(build_html_deck.HtmlDeckError, "证据"):
            self.build(data)

    def test_rejects_deck_without_gradient_page(self):
        data = manifest(self.png)
        data["slides"][0]["backgroundGradient"] = None
        data["slides"][0]["backgroundColor"] = "#FFFFFF"
        data["slides"][4]["elements"] = [element for element in data["slides"][4]["elements"]
                                         if not element.get("fillGradient")]
        with self.assertRaisesRegex(build_html_deck.HtmlDeckError, "渐变或色块"):
            self.build(data)

    def test_rejects_svg_data_uri_image(self):
        data = manifest(self.png)
        data["slides"][4]["elements"][2]["src"] = "data:image/svg+xml;base64,PHN2Zy8+"
        with self.assertRaisesRegex(build_html_deck.HtmlDeckError, "data URI 不支持"):
            self.build(data)

    def test_rejects_protocol_relative_image(self):
        data = manifest(self.png)
        data["slides"][4]["elements"][2]["src"] = "//example.com/image.png"
        with self.assertRaisesRegex(build_html_deck.HtmlDeckError, "远程图片"):
            self.build(data)

    def test_rejects_invalid_raster_payload(self):
        data = manifest(self.png)
        data["slides"][4]["elements"][2]["src"] = "data:image/png;base64,bm90LWEtcG5n"
        with self.assertRaisesRegex(build_html_deck.HtmlDeckError, "有效栅格图片"):
            self.build(data)

    def test_rejects_empty_deck(self):
        data = manifest(self.png)
        data["slides"] = []
        with self.assertRaisesRegex(build_html_deck.HtmlDeckError, "页数"):
            self.build(data)


if __name__ == "__main__":
    unittest.main()
