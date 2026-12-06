package com.aiworker.tool.builtin;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class HtmlDeckRenderToolTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void rejectsInvalidContractsWithPageAndElementDetails(@TempDir Path tempDir) throws Exception {
        String valid = Files.readString(Path.of("src/main/resources/skills/deck-studio/examples/report.html"));
        Path assets = tempDir.resolve("html-assets");
        Files.createDirectories(assets);
        Path exampleAssets = Path.of("src/main/resources/skills/deck-studio/examples/html-assets");
        try (var files = Files.list(exampleAssets)) {
            for (Path file : files.toList()) {
                Files.copy(file, assets.resolve(file.getFileName()));
            }
        }
        HtmlDeckRenderTool tool = new HtmlDeckRenderTool(objectMapper);
        Path wrongCount = tempDir.resolve("count.html");
        Files.writeString(wrongCount, valid.replace("data-page-target=\"6\"", "data-page-target=\"7\""));
        JsonNode countResult = objectMapper.readTree(tool.render_html_deck(wrongCount.toString(), tempDir.resolve("count").toString(), null));
        assertEquals(false, countResult.path("ok").asBoolean());
        assertTrue(countResult.path("error").asText().contains("页数不符"), countResult.toString());

        Path overflow = tempDir.resolve("overflow.html");
        Files.writeString(overflow, valid.replace("width:740px;height:170px;font-size:64px", "width:740px;height:20px;font-size:64px"));
        JsonNode overflowResult = objectMapper.readTree(tool.render_html_deck(overflow.toString(), tempDir.resolve("overflow").toString(), null));
        assertEquals(false, overflowResult.path("ok").asBoolean());
        assertTrue(overflowResult.path("error").asText().contains("文字溢出"), overflowResult.toString());

        Path remote = tempDir.resolve("remote.html");
        Files.writeString(remote, valid.replace("src=\"html-assets/growth.png\"", "src=\"https://example.com/growth.png\""));
        JsonNode remoteResult = objectMapper.readTree(tool.render_html_deck(remote.toString(), tempDir.resolve("remote").toString(), null));
        assertEquals(false, remoteResult.path("ok").asBoolean());
        assertTrue(remoteResult.path("error").asText().contains("远程图片"), remoteResult.toString());

        Path nested = tempDir.resolve("nested.html");
        Files.writeString(nested, valid.replace(
                "width:18px;height:720px;background:#4C81B7\"></div>",
                "width:18px;height:720px;background:#4C81B7\"><span data-ppt=\"text\">嵌套内容</span></div>"));
        JsonNode nestedResult = objectMapper.readTree(tool.render_html_deck(nested.toString(), tempDir.resolve("nested").toString(), null));
        assertEquals(false, nestedResult.path("ok").asBoolean());
        assertTrue(nestedResult.path("error").asText().contains("嵌套"), nestedResult.toString());

        Path background = tempDir.resolve("background.html");
        Files.writeString(background, valid.replace("data-ppt=\"rect\" style=\"position:absolute;left:0;top:0;width:18px", "style=\"position:absolute;left:0;top:0;width:18px"));
        JsonNode backgroundResult = objectMapper.readTree(tool.render_html_deck(background.toString(), tempDir.resolve("background").toString(), null));
        assertEquals(false, backgroundResult.path("ok").asBoolean());
        assertTrue(backgroundResult.path("error").asText().contains("未标注"), backgroundResult.toString());

        Path inline = tempDir.resolve("inline.html");
        Files.writeString(inline, valid.replace("2026 年度<br>经营与交付汇报", "<span>2026 年度</span><br>经营与交付汇报"));
        JsonNode inlineResult = objectMapper.readTree(tool.render_html_deck(inline.toString(), tempDir.resolve("inline").toString(), null));
        assertEquals(false, inlineResult.path("ok").asBoolean());
        assertTrue(inlineResult.path("error").asText().contains("行内混排"), inlineResult.toString());

        Path wrongNode = tempDir.resolve("wrong-node.html");
        Files.writeString(wrongNode, valid.replace(
                "<img data-ppt=\"image\" src=\"html-assets/abstract-brand.png\" alt=\"抽象增长与经营架构\" style=\"position:absolute;left:850px;top:120px;width:360px;height:480px;object-fit:cover\">",
                "<div data-ppt=\"image\" style=\"position:absolute;left:850px;top:120px;width:360px;height:480px\"></div>"));
        JsonNode wrongNodeResult = objectMapper.readTree(tool.render_html_deck(wrongNode.toString(), tempDir.resolve("wrong-node").toString(), null));
        assertEquals(false, wrongNodeResult.path("ok").asBoolean());
        assertTrue(wrongNodeResult.path("error").asText().contains("必须使用 <img>"), wrongNodeResult.toString());

        Path svg = tempDir.resolve("svg.html");
        Files.writeString(svg, valid.replace("src=\"html-assets/growth.png\"", "src=\"data:image/svg+xml;base64,PHN2Zy8+\""));
        JsonNode svgResult = objectMapper.readTree(tool.render_html_deck(svg.toString(), tempDir.resolve("svg").toString(), null));
        assertEquals(false, svgResult.path("ok").asBoolean());
        assertTrue(svgResult.path("error").asText().contains("data URI 不支持"), svgResult.toString());

        Path example = Path.of("src/main/resources/skills/deck-studio/examples/html-assets/growth.png")
                .toAbsolutePath().normalize();
        Path broken = tempDir.resolve("broken.html");
        Files.writeString(broken, valid.replace("src=\"html-assets/growth.png\"", "src=\"" + example.resolveSibling("missing.png").toUri() + "\""));
        JsonNode brokenResult = objectMapper.readTree(tool.render_html_deck(broken.toString(), tempDir.resolve("broken").toString(), null));
        assertEquals(false, brokenResult.path("ok").asBoolean());
        assertTrue(brokenResult.path("error").asText().contains("未加载"), brokenResult.toString());

        Path zeroSize = tempDir.resolve("zero-size.png");
        Files.writeString(zeroSize, "not a png");
        Path unloaded = tempDir.resolve("unloaded.html");
        Files.writeString(unloaded, valid.replace("src=\"html-assets/growth.png\"", "src=\"" + zeroSize.toUri() + "\""));
        JsonNode unloadedResult = objectMapper.readTree(tool.render_html_deck(unloaded.toString(), tempDir.resolve("unloaded").toString(), null));
        assertEquals(false, unloadedResult.path("ok").asBoolean());
        assertTrue(unloadedResult.path("error").asText().contains("未加载"), unloadedResult.toString());
    }

    @Test
    void rendersHtmlDeckToManifestAndSlideImages(@TempDir Path tempDir) throws Exception {
        Path html = Path.of("src/main/resources/skills/deck-studio/examples/report.html")
                .toAbsolutePath().normalize();
        Path output = tempDir.resolve("rendered");
        HtmlDeckRenderTool tool = new HtmlDeckRenderTool(objectMapper);

        String result = tool.render_html_deck(html.toString(), output.toString(), null);

        JsonNode summary = objectMapper.readTree(result);
        assertTrue(summary.path("ok").asBoolean(), result);
        assertEquals(6, summary.path("slides").asInt());
        Path manifest = Path.of(summary.path("manifest").asText());
        assertTrue(Files.isRegularFile(manifest));
        JsonNode payload = objectMapper.readTree(Files.readString(manifest));
        assertEquals(6, payload.path("slides").size());
        assertTrue(payload.path("slides").path(0).path("elements").findValuesAsText("type").contains("text"));
        JsonNode header = payload.path("slides").path(3).path("elements").findValues("rows").get(0).get(0).get(0);
        assertEquals("rgb(19, 45, 134)", header.path("backgroundColor").asText(), header.toString());
        for (JsonNode element : payload.path("slides").path(0).path("elements")) {
            if ("text".equals(element.path("type").asText())) {
                assertTrue(java.util.Set.of("left", "center", "right").contains(element.path("textAlign").asText()),
                        element.toString());
            }
        }
        for (int index = 1; index <= 6; index++) {
            Path png = output.resolve("slide-%02d.png".formatted(index));
            assertTrue(Files.size(png) > 1000, png.toString());
        }
    }
}
