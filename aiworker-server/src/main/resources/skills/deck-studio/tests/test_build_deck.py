import copy
import json
import sys
import tempfile
import unittest
import zipfile
from pathlib import Path

from pptx import Presentation

SKILL = Path(__file__).resolve().parents[1]
sys.dont_write_bytecode = True
sys.path.insert(0, str(SKILL / "scripts"))
import build_deck  # noqa: E402
import fit_text  # noqa: E402


def example_spec() -> dict:
    return json.loads((SKILL / "examples" / "report.json").read_text(encoding="utf-8"))


class BuildDeckTest(unittest.TestCase):
    def test_page_target_rules(self):
        with self.assertRaises(build_deck.DeckError):
            build_deck.resolve_page_target({"pageTarget": 99})
        with self.assertRaises(build_deck.DeckError):
            build_deck.resolve_page_target({"pageTarget": 2})
        self.assertEqual(build_deck.resolve_page_target({"pageTarget": 16}), 16)
        self.assertEqual(build_deck.resolve_page_target({}, 12), 12)
        self.assertEqual(build_deck.resolve_page_target({}), build_deck.MIN_PAGES)
        # scenario no longer implies a page count; meta is advisory only.
        self.assertEqual(build_deck.resolve_page_target({"scenario": "proposal"}), 6)

    def test_builds_ten_page_example(self):
        out = Path(tempfile.mkdtemp()) / "report.pptx"
        summary = build_deck.build(SKILL / "examples" / "report.json", out)
        self.assertEqual(summary["slides"], 10)
        self.assertEqual(summary["pageTarget"], 10)
        prs = Presentation(str(out))
        self.assertEqual(len(prs.slides), 10)
        texts = "\n".join(t for slide in prs.slides for t in build_deck.texts_of(slide))
        self.assertIn("2026年度工作汇报", texts)
        self.assertNotIn("Lorem ipsum", texts)
        self.assertNotIn("LOGO", texts)
        charts = sum(
            1
            for slide in prs.slides
            for shape in build_deck.shape_index(slide).values()
            if shape.has_chart
        )
        self.assertGreaterEqual(charts, 2)

    def test_rejects_wrong_page_count(self):
        spec = example_spec()
        spec["meta"]["pageTarget"] = 12
        deck = Path(tempfile.mkdtemp()) / "bad.json"
        deck.write_text(json.dumps(spec, ensure_ascii=False), encoding="utf-8")
        with self.assertRaises(build_deck.DeckError) as ctx:
            build_deck.build(deck, deck.with_suffix(".pptx"))
        message = str(ctx.exception)
        self.assertIn("页数不符", message)
        self.assertIn("还差 2 页", message)

    def test_page_target_omitted_uses_slide_count(self):
        spec = example_spec()
        spec["meta"].pop("pageTarget", None)
        deck = Path(tempfile.mkdtemp()) / "auto.json"
        deck.write_text(json.dumps(spec, ensure_ascii=False), encoding="utf-8")
        summary = build_deck.build(deck, deck.with_suffix(".pptx"))
        self.assertEqual(summary["pageTarget"], 10)

    def test_rejects_multi_series_chart(self):
        spec = example_spec()
        chart_page = next(s for s in spec["slides"] if s.get("archetype") == "chart")
        series = chart_page["chart"]["series"][0]
        chart_page["chart"]["series"].append(
            {"name": "基线", "values": list(series["values"])}
        )
        deck = Path(tempfile.mkdtemp()) / "multi.json"
        deck.write_text(json.dumps(spec, ensure_ascii=False), encoding="utf-8")
        with self.assertRaises(build_deck.DeckError) as ctx:
            build_deck.build(deck, deck.with_suffix(".pptx"))
        self.assertIn("只允许 1 组", str(ctx.exception))

    def build_ok(self, mutate) -> dict:
        spec = example_spec()
        mutate(spec)
        deck = Path(tempfile.mkdtemp()) / "ok.json"
        deck.write_text(json.dumps(spec, ensure_ascii=False), encoding="utf-8")
        return build_deck.build(deck, deck.with_suffix(".pptx"))

    def build_mutated(self, mutate) -> str:
        spec = example_spec()
        mutate(spec)
        deck = Path(tempfile.mkdtemp()) / "mutated.json"
        deck.write_text(json.dumps(spec, ensure_ascii=False), encoding="utf-8")
        with self.assertRaises(build_deck.DeckError) as ctx:
            build_deck.build(deck, deck.with_suffix(".pptx"))
        return str(ctx.exception)

    @staticmethod
    def font_sizes(pptx: str, text: str) -> list:
        prs = Presentation(pptx)
        sizes = []
        for slide in prs.slides:
            for shape in build_deck.shape_index(slide).values():
                if not shape.has_text_frame or text not in shape.text_frame.text:
                    continue
                for para in shape.text_frame.paragraphs:
                    for run in para.runs:
                        if run.font.size:
                            sizes.append(run.font.size.pt)
        return sizes

    def test_cover_title_shrinks_instead_of_failing(self):
        summary = self.build_ok(
            lambda s: s["slides"][0].__setitem__("title", "定点评审与质量管控周报")
        )
        sizes = self.font_sizes(summary["output"], "定点评审与质量管控周报")
        self.assertTrue(sizes)
        self.assertLess(min(sizes), 60)

    def test_toc_title_shrinks_instead_of_failing(self):
        summary = self.build_ok(
            lambda s: s["slides"][1]["items"][0].__setitem__("title", "定点评审持续迭代")
        )
        sizes = self.font_sizes(summary["output"], "定点评审持续迭代")
        self.assertTrue(sizes)
        self.assertLess(min(sizes), 30)

    def test_themes4_header_shrinks_before_clipping(self):
        summary = self.build_ok(
            lambda s: next(x for x in s["slides"] if x.get("archetype") == "themes4")
            .__setitem__("header", "规则变更详情")
        )
        sizes = self.font_sizes(summary["output"], "规则变更详情")
        self.assertTrue(sizes)
        self.assertLess(min(sizes), 44)

    def test_card_group_shrinks_uniformly(self):
        def mutate(spec):
            page = next(x for x in spec["slides"] if x.get("archetype") == "points4")
            page["items"][0]["title"] = "交付效率显著提升"
        summary = self.build_ok(mutate)
        # The sibling card keeps its own template size (24pt here), so the
        # whole title group must land on the same scale step instead.
        long_sizes = self.font_sizes(summary["output"], "交付效率显著提升")
        peer_sizes = self.font_sizes(summary["output"], "质量稳步改善")
        self.assertTrue(long_sizes and peer_sizes)
        self.assertEqual(len(set(long_sizes)), 1)
        long_scale = long_sizes[-1] / 20.0
        peer_scale = peer_sizes[-1] / 24.0
        self.assertAlmostEqual(long_scale, peer_scale, places=2)
        self.assertLess(long_scale, 0.96)

    def test_rejects_text_that_cannot_fit_even_at_floor(self):
        message = self.build_mutated(
            lambda s: next(x for x in s["slides"] if x.get("archetype") == "points4")["items"][0]
            .__setitem__("sub", "物料描述为空已修复并且还需要补充说明单据校验与报告上传的完整流程")
        )
        self.assertIn("放不下", message)
        self.assertIn("76%", message)

    def test_budget_overflow_only_warns(self):
        summary = self.build_ok(
            lambda s: next(x for x in s["slides"] if x.get("archetype") == "points4")
            .__setitem__("subheader", "关键结果说明与后续工作计划要点汇总说明")
        )
        self.assertTrue(any("subheader" in w for w in summary["warnings"]))

    def test_accent_theme_recolor(self):
        summary = self.build_ok(lambda s: s["meta"].__setitem__("accent", "#1F6FEB"))
        with zipfile.ZipFile(summary["output"]) as zf:
            themes = [n for n in zf.namelist() if n.startswith("ppt/theme/theme")]
            blobs = {n: zf.read(n).decode("utf-8") for n in themes}
        self.assertTrue(all("1F6FEB" in b for b in blobs.values()))
        self.assertFalse(any("132D86" in b for b in blobs.values()))

    def test_rhythm_warns_on_adjacent_same_archetype(self):
        def mutate(spec):
            index = next(i for i, x in enumerate(spec["slides"])
                         if x.get("archetype") == "points4")
            spec["slides"].insert(index + 1, copy.deepcopy(spec["slides"][index]))
            spec["meta"].pop("pageTarget", None)
        summary = self.build_ok(mutate)
        self.assertTrue(any("连续使用" in w for w in summary["warnings"]))

    def test_pool_exhaustion_lists_free_archetypes(self):
        def mutate(spec):
            page = copy.deepcopy(next(x for x in spec["slides"] if x.get("archetype") == "points4"))
            inserts = []
            for i in range(7):
                extra = copy.deepcopy(page)
                for j, item in enumerate(extra["items"], 1):
                    item["title"] = f"补充{i}{j}"
                inserts.append(extra)
            spec["slides"][3:3] = inserts
            spec["meta"].pop("pageTarget", None)
        message = self.build_mutated(mutate)
        self.assertIn("超出模板池", message)
        self.assertIn("仍有模板余量", message)

    def test_mixed_width_title_within_budget(self):
        # 7 characters but only 5.4 汉字 wide, so the card still holds it.
        summary = self.build_ok(
            lambda s: next(x for x in s["slides"] if x.get("archetype") == "themes4")
            ["items"][0].__setitem__("title", "仅ROHS必传")
        )
        self.assertEqual(summary["slides"], 10)

    @staticmethod
    def extra_pages() -> list:
        return [
            {"archetype": "bullets", "header": "本周重点", "items": [
                {"title": "定点评审", "desc": "完成三场定点评审并关闭遗留问题"},
                {"title": "质量看板", "desc": "上线质量看板，按周跟踪一次通过率"},
                {"title": "交付节奏", "desc": "两条产线按周对齐交付计划"},
                {"title": "知识沉淀", "desc": "复盘纪要归档到知识库"},
                {"title": "风险跟踪", "desc": "关键物料缺口滚动更新"},
                {"title": "客户反馈", "desc": "客户问题四十八小时内闭环"},
            ]},
            {"archetype": "table", "header": "问题清单",
             "columns": ["问题", "负责人", "状态"],
             "rows": [["物料描述为空", "张三", "已修复"],
                      ["报告上传失败", "李四", "处理中"],
                      ["单据校验缺失", "王五", "待排期"]]},
            {"archetype": "stats", "header": "关键数据", "items": [
                {"value": "58,362", "label": "交付总量"},
                {"value": "98.6%", "label": "按期率"},
                {"value": "3.2%", "label": "一次不通过率"},
            ], "footnote": "数据口径：2026 年 1–11 月"},
        ]

    def test_generated_archetypes_build(self):
        def mutate(spec):
            spec["slides"][4:4] = copy.deepcopy(self.extra_pages())
            spec["meta"].pop("pageTarget", None)
        summary = self.build_ok(mutate)
        self.assertEqual(summary["slides"], 13)
        prs = Presentation(summary["output"])
        bullets_text = "\n".join(build_deck.texts_of(prs.slides[4]))
        self.assertIn("本周重点", bullets_text)
        self.assertIn("定点评审", bullets_text)
        table_slide = prs.slides[5]
        table = next(sh.table for sh in table_slide.shapes if sh.has_table)
        self.assertEqual(len(table.columns), 3)
        self.assertEqual(len(table.rows), 4)
        self.assertEqual(table.cell(1, 0).text, "物料描述为空")
        self.assertEqual(table.cell(0, 2).text, "状态")
        stats_text = "\n".join(build_deck.texts_of(prs.slides[6]))
        self.assertIn("交付总量", stats_text)
        self.assertIn("数据口径", stats_text)

    def test_bullets_reject_unfit_desc(self):
        def mutate(spec):
            pages = copy.deepcopy(self.extra_pages())
            pages[0]["items"][0]["desc"] = "物料描述为空已经修复并且还需要补充说明单据校验与报告上传的完整流程以及客户反馈的闭环机制与知识库归档安排" * 4
            spec["slides"][4:4] = pages
            spec["meta"].pop("pageTarget", None)
        message = self.build_mutated(mutate)
        self.assertIn("放不下", message)

    def test_table_rejects_unfit_cell(self):
        def mutate(spec):
            pages = copy.deepcopy(self.extra_pages())
            pages[1]["rows"][0][0] = "物料描述为空并且需要补充说明单据校验与报告上传的完整流程以及客户反馈闭环机制与知识库归档安排和后续跟踪计划与责任人确认" * 2
            spec["slides"][4:4] = pages
            spec["meta"].pop("pageTarget", None)
        message = self.build_mutated(mutate)
        self.assertIn("列放不下", message)
        self.assertIn("列宽", message)

    def test_table_requires_matching_cells(self):
        def mutate(spec):
            pages = copy.deepcopy(self.extra_pages())
            pages[1]["rows"][0] = ["只有一列"]
            spec["slides"][4:4] = pages
            spec["meta"].pop("pageTarget", None)
        message = self.build_mutated(mutate)
        self.assertIn("应与 columns", message)


class FitTextTest(unittest.TestCase):
    def test_size_override_changes_verdict(self):
        prs = Presentation(str(SKILL / "templates" / "template-sm.pptx"))
        slide = prs.slides[2]
        index = build_deck.shape_index(slide)
        shape = index[263]  # a 2.29in card title box
        text = "定点评审持续迭代加长版本"
        big = fit_text.check_text_fits(shape, text, "第 4 页", "title")
        small = fit_text.check_text_fits(shape, text, "第 4 页", "title", size_pt=12)
        self.assertIsNotNone(big)
        self.assertIsNone(small)


if __name__ == "__main__":
    unittest.main()