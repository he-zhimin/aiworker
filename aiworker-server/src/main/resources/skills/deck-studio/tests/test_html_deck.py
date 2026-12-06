import copy
import json
import sys
import tempfile
import unittest
from pathlib import Path

from pptx import Presentation
from pptx.enum.shapes import MSO_SHAPE_TYPE
from pptx.enum.dml import MSO_FILL_TYPE

SKILL = Path(__file__).resolve().parents[1]
sys.dont_write_bytecode = True
sys.path.insert(0, str(SKILL / "scripts"))
import build_html_deck  # noqa: E402


def text(value="可编辑文本", **overrides):
    item = {
        "id": "text-1", "type": "text", "x": 72, "y": 72,
        "width": 500, "height": 80, "text": value,
        "fontSize": 32, "fontWeight": 700, "color": "#132D86",
        "textAlign": "left", "lineHeight": 44, "fontFamily": "Microsoft YaHei",
    }
    item.update(overrides)
    return item


def manifest():
    slides = []
    for index in range(1, 7):
        slides.append({
            "index": index,
            "backgroundColor": "#0B1F4B" if index == 1 else "#F5F8FC",
            "notes": f"第{index}页备注",
            "elements": [text(f"第{index}页标题", id=f"text-{index}")],
        })
    slides[0]["elements"].extend([
        {
            "id": "cover-image", "type": "image", "x": 850, "y": 120,
            "width": 360, "height": 480,
            "src": str(SKILL / "examples" / "html-assets" / "abstract-brand.png"),
        },
        {
            "id": "cover-shape", "type": "rect", "x": 900, "y": 80,
            "width": 200, "height": 200, "fillColor": "#4C81B7",
            "radius": 24, "borderColor": "#A2B9CC", "borderWidth": 2,
        },
    ])
    slides[1]["elements"].append({
        "id": "rule", "type": "line", "x": 72, "y": 200,
        "width": 600, "height": 3, "fillColor": "#4C81B7",
    })
    slides[2]["elements"].append({
        "id": "chart-1", "type": "chart", "x": 72, "y": 180,
        "width": 800, "height": 400,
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
        "id": "table-1", "type": "table", "x": 72, "y": 180,
        "width": 900, "height": 300,
        "rows": [[
            {"text": "事项", "header": True, "backgroundColor": "#132D86",
             "color": "#FFFFFF", "fontSize": 18, "fontWeight": 700, "textAlign": "left"},
            {"text": "状态", "header": True, "backgroundColor": "#132D86",
             "color": "#FFFFFF", "fontSize": 18, "fontWeight": 700, "textAlign": "left"},
        ], [
            {"text": "交付看板", "header": False, "backgroundColor": "#FFFFFF",
             "color": "#26364D", "fontSize": 16, "fontWeight": 400, "textAlign": "left"},
            {"text": "进行中", "header": False, "backgroundColor": "#E8F0F8",
             "color": "#26364D", "fontSize": 16, "fontWeight": 400, "textAlign": "left"},
        ]],
    })
    slides[4]["elements"].append({
        "id": "image-1", "type": "image", "x": 0, "y": 0,
        "width": 720, "height": 720,
        "src": str(SKILL / "examples" / "html-assets" / "growth.png"),
    })
    return {
        "version": 1, "width": 1280, "height": 720,
        "pageTarget": 6, "source": str(SKILL / "examples" / "report.html"),
        "slides": slides,
    }


class BuildHtmlDeckTest(unittest.TestCase):
    def build(self, data, out=None):
        root = Path(tempfile.mkdtemp())
        source = root / "manifest.json"
        source.write_text(json.dumps(data, ensure_ascii=False), encoding="utf-8")
        return build_html_deck.build(source, out or root / "deck.pptx")

    def test_builds_native_editable_objects(self):
        summary = self.build(manifest())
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

    def test_rounded_rectangle_radius_is_applied(self):
        summary = self.build(manifest())
        prs = Presentation(summary["output"])
        rounded = next(shape for shape in prs.slides[0].shapes if shape.name.startswith("Rounded Rectangle"))
        self.assertAlmostEqual(rounded.adjustments[0], 0.12, places=4)

    def test_table_cells_and_text_styles_are_preserved(self):
        summary = self.build(manifest())
        prs = Presentation(summary["output"])
        table = next(shape.table for shape in prs.slides[3].shapes if shape.has_table)
        self.assertEqual(table.cell(1, 0).text, "交付看板")
        title = next(shape for shape in prs.slides[0].shapes if shape.has_text_frame and shape.text == "第1页标题")
        self.assertEqual(title.text_frame.paragraphs[0].runs[0].font.size.pt, 24)
        self.assertTrue(title.text_frame.paragraphs[0].runs[0].font.bold)

    def test_transparent_table_cell_does_not_become_black(self):
        data = manifest()
        data["slides"][3]["elements"][1]["rows"][1][0]["backgroundColor"] = "rgba(0, 0, 0, 0)"
        summary = self.build(data)
        prs = Presentation(summary["output"])
        table = next(shape.table for shape in prs.slides[3].shapes if shape.has_table)
        self.assertEqual(table.cell(1, 0).fill.type, MSO_FILL_TYPE.BACKGROUND)

    def test_accepts_negative_chart_values(self):
        data = manifest()
        data["slides"][2]["elements"][1]["chart"]["series"][0]["values"] = [-4, 2, 8]
        summary = self.build(data)
        prs = Presentation(summary["output"])
        chart = next(shape.chart for shape in prs.slides[2].shapes if shape.has_chart)
        self.assertEqual(list(chart.series[0].values), [-4.0, 2.0, 8.0])

    def test_accepts_windows_file_uri_image(self):
        data = manifest()
        data["slides"][4]["elements"][1]["src"] = (SKILL / "examples" / "html-assets" / "growth.png").as_uri()
        summary = self.build(data)
        prs = Presentation(summary["output"])
        self.assertTrue(any(shape.shape_type == MSO_SHAPE_TYPE.PICTURE for shape in prs.slides[4].shapes))

    def test_table_dimensions_follow_manifest(self):
        data = manifest()
        data["slides"][3]["elements"][1]["columnWidths"] = [600, 300]
        data["slides"][3]["elements"][1]["rowHeights"] = [100, 200]
        summary = self.build(data)
        prs = Presentation(summary["output"])
        table = next(shape.table for shape in prs.slides[3].shapes if shape.has_table)
        self.assertAlmostEqual(table.columns[0].width / 914400, 600 / 96, places=4)
        self.assertAlmostEqual(table.rows[1].height / 914400, 200 / 96, places=4)

    def test_rejects_wrong_page_count(self):
        data = manifest()
        data["pageTarget"] = 8
        with self.assertRaisesRegex(build_html_deck.HtmlDeckError, "页数不符.*6.*8"):
            self.build(data)

    def test_rejects_out_of_bounds_element(self):
        data = manifest()
        data["slides"][0]["elements"][0]["x"] = 1270
        with self.assertRaisesRegex(build_html_deck.HtmlDeckError, "越界"):
            self.build(data)

    def test_rejects_remote_image(self):
        data = manifest()
        data["slides"][4]["elements"][1]["src"] = "https://example.com/image.png"
        with self.assertRaisesRegex(build_html_deck.HtmlDeckError, "远程图片"):
            self.build(data)

    def test_rejects_unsupported_chart_type(self):
        data = manifest()
        data["slides"][2]["elements"][1]["chart"]["type"] = "radar"
        with self.assertRaisesRegex(build_html_deck.HtmlDeckError, "图表类型"):
            self.build(data)

    def test_rejects_missing_image(self):
        data = manifest()
        data["slides"][4]["elements"][1]["src"] = "/missing/image.png"
        with self.assertRaisesRegex(build_html_deck.HtmlDeckError, "图片不存在"):
            self.build(data)

    def test_rejects_invalid_color(self):
        data = manifest()
        data["slides"][0]["elements"][0]["color"] = "not-a-color"
        with self.assertRaisesRegex(build_html_deck.HtmlDeckError, "颜色"):
            self.build(data)

    def test_rejects_duplicate_slide_index(self):
        data = manifest()
        data["slides"][1]["index"] = 1
        with self.assertRaisesRegex(build_html_deck.HtmlDeckError, "页码"):
            self.build(data)

    def test_reports_visual_quality_metrics(self):
        summary = self.build(manifest())
        metrics = summary["visualQuality"]
        self.assertEqual(metrics["slides"], 6)
        self.assertGreaterEqual(metrics["imagePages"], 2)
        self.assertGreaterEqual(metrics["darkPages"], 1)
        self.assertGreaterEqual(metrics["uniqueColors"], 4)
        self.assertGreaterEqual(metrics["richColorPages"], 3)
        self.assertGreaterEqual(metrics["layoutTypes"], 3)
        self.assertEqual(metrics["consecutiveWhitePages"], [])

    def test_rejects_all_white_deck_without_images_or_charts(self):
        data = manifest()
        for slide in data["slides"]:
            slide["backgroundColor"] = "#FFFFFF"
            slide["elements"] = [slide["elements"][0]]
        with self.assertRaisesRegex(build_html_deck.HtmlDeckError, "视觉质量.*全白.*无图片"):
            self.build(data)

    def test_rejects_deck_without_enough_image_pages(self):
        data = manifest()
        for slide in data["slides"]:
            slide["elements"] = [element for element in slide["elements"] if element["type"] != "image"]
        with self.assertRaisesRegex(build_html_deck.HtmlDeckError, "图片页"):
            self.build(data)

    def test_rejects_consecutive_white_backgrounds(self):
        data = manifest()
        data["slides"][2]["backgroundColor"] = "#FFFFFF"
        data["slides"][3]["backgroundColor"] = "#FFFFFF"
        with self.assertRaisesRegex(build_html_deck.HtmlDeckError, "连续白底"):
            self.build(data)

    def test_rejects_svg_data_uri_image(self):
        data = manifest()
        data["slides"][4]["elements"][1]["src"] = "data:image/svg+xml;base64,PHN2Zy8+"
        with self.assertRaisesRegex(build_html_deck.HtmlDeckError, "data URI 不支持"):
            self.build(data)

    def test_rejects_protocol_relative_image(self):
        data = manifest()
        data["slides"][4]["elements"][1]["src"] = "//example.com/image.png"
        with self.assertRaisesRegex(build_html_deck.HtmlDeckError, "远程图片"):
            self.build(data)

    def test_rejects_invalid_raster_payload(self):
        data = manifest()
        data["slides"][4]["elements"][1]["src"] = "data:image/png;base64,bm90LWEtcG5n"
        with self.assertRaisesRegex(build_html_deck.HtmlDeckError, "有效栅格图片"):
            self.build(data)

    def test_rejects_empty_deck(self):
        data = manifest()
        data["slides"] = []
        with self.assertRaisesRegex(build_html_deck.HtmlDeckError, "页数"):
            self.build(data)


if __name__ == "__main__":
    unittest.main()
