package com.aiworker.tool.builtin;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.microsoft.playwright.Browser;
import com.microsoft.playwright.BrowserContext;
import com.microsoft.playwright.BrowserType;
import com.microsoft.playwright.Locator;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.Playwright;
import com.microsoft.playwright.options.ScreenshotType;
import com.microsoft.playwright.options.WaitUntilState;
import com.aiworker.tool.browser.BrowserLauncher;
import com.aiworker.tool.guard.WorkspacePathGuard;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.lang.Nullable;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

@Slf4j
@Component
public class HtmlDeckRenderTool {

    private static final int WIDTH = 1280;
    private static final int HEIGHT = 720;
    private static final String EXTRACTOR = "/skills/deck-studio/scripts/extract_html_deck.js";

    private final ObjectMapper objectMapper;

    public HtmlDeckRenderTool(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    @Tool(description = """
        Render a constrained HTML slide deck to a manifest JSON and per-slide PNG previews.
        The HTML must contain 1280x720 section.slide elements and data-ppt annotations.
        Use this before runSkillScript("deck-studio", "scripts/build_html_deck.py") to create
        a native editable PPTX. Remote resources are blocked. Returns manifest and previewDir paths.
        """)
    public String render_html_deck(
            @ToolParam(description = "Path to the local .html deck inside the workspace") String filePath,
            @ToolParam(description = "Output directory for manifest.json and slide-NN.png; defaults to <html-name>_html next to the HTML", required = false)
            String outputDir,
            @Nullable ToolContext ctx) {
        try {
            Path html = validateHtml(filePath, ctx);
            Path output = outputDir == null || outputDir.isBlank()
                    ? html.resolveSibling(html.getFileName().toString().replaceFirst("\\.html?$", "") + "_html")
                    : WorkspacePathGuard.validatePath(outputDir, ctx);
            if (Files.exists(output) && !Files.isDirectory(output)) {
                return error("输出目录已存在且不是目录：" + output);
            }
            Files.createDirectories(output);
            List<String> remoteRequests = new CopyOnWriteArrayList<>();
            String extractor;
            try (var stream = getClass().getResourceAsStream(EXTRACTOR)) {
                if (stream == null) {
                    return error("缺少 HTML 提取脚本：" + EXTRACTOR);
                }
                extractor = new String(stream.readAllBytes(), StandardCharsets.UTF_8);
            }

            Playwright playwright = Playwright.create();
            Browser browser = playwright.chromium().launch(new BrowserType.LaunchOptions()
                    .setHeadless(true)
                    .setArgs(BrowserLauncher.chromiumLaunchArgs()));
            try (BrowserContext context = browser.newContext(new Browser.NewContextOptions()
                    .setViewportSize(WIDTH, HEIGHT)
                    .setDeviceScaleFactor(2.0)
                    .setJavaScriptEnabled(false))) {
                context.route("**/*", route -> {
                    String url = route.request().url();
                    if (url.startsWith("http://") || url.startsWith("https://")) {
                        remoteRequests.add(url);
                        route.abort();
                    } else {
                        route.resume();
                    }
                });
                Page page = context.newPage();
                page.setDefaultTimeout(20_000);
                page.navigate(html.toUri().toString(), new Page.NavigateOptions()
                        .setWaitUntil(WaitUntilState.LOAD));
                page.evaluate("() => document.fonts.ready");
                Object extracted = page.evaluate(extractor);
                JsonNode manifest = objectMapper.valueToTree(extracted);
                if (!remoteRequests.isEmpty()) {
                    return error("HTML 尝试加载远程资源，已拦截：" + remoteRequests.getFirst());
                }
                validateImages(manifest, html, ctx);
                ((ObjectNode) manifest).put("source", html.toString());
                Path manifestPath = output.resolve("manifest.json");
                objectMapper.writerWithDefaultPrettyPrinter().writeValue(manifestPath.toFile(), manifest);

                JsonNode slides = manifest.path("slides");
                Locator locator = page.locator("section.slide");
                for (int index = 0; index < slides.size(); index++) {
                    Path png = output.resolve("slide-%02d.png".formatted(index + 1));
                    locator.nth(index).screenshot(new Locator.ScreenshotOptions()
                            .setPath(png)
                            .setType(ScreenshotType.PNG));
                }
                ObjectNode summary = objectMapper.createObjectNode();
                summary.put("ok", true);
                summary.put("manifest", manifestPath.toString());
                summary.put("previewDir", output.toString());
                summary.put("slides", slides.size());
                return objectMapper.writeValueAsString(summary);
            } catch (Exception e) {
                log.warn("[HtmlDeckRender] render failed for {}: {}", html, e.getMessage());
                return error(e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
            } finally {
                browser.close();
                playwright.close();
            }
        } catch (Exception e) {
            log.warn("[HtmlDeckRender] validation failed: {}", e.getMessage());
            return error(e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
        }
    }

    private Path validateHtml(String filePath, @Nullable ToolContext ctx) throws Exception {
        Path path = WorkspacePathGuard.validatePath(filePath, ctx);
        if (!Files.isRegularFile(path)) {
            throw new IllegalArgumentException("HTML 文件不存在：" + path);
        }
        String name = path.getFileName().toString().toLowerCase();
        if (!name.endsWith(".html") && !name.endsWith(".htm")) {
            throw new IllegalArgumentException("文件必须是 .html 或 .htm：" + path);
        }
        return path.toRealPath();
    }

    private void validateImages(JsonNode manifest, Path html, @Nullable ToolContext ctx) throws Exception {
        for (JsonNode slide : manifest.path("slides")) {
            for (JsonNode element : slide.path("elements")) {
                if (!"image".equals(element.path("type").asText())) {
                    continue;
                }
                String where = "第 %s 页元素 '%s'".formatted(slide.path("index").asText(), element.path("id").asText());
                String src = element.path("src").asText("");
                if (src.toLowerCase().startsWith("data:image/")) {
                    if (!src.matches("(?is)^data:image/(png|jpe?g);base64,.+")) {
                        throw new IllegalArgumentException(where + " data URI 不支持：仅允许 PNG/JPEG 栅格图片，禁止 SVG");
                    }
                    continue;
                }
                if (src.startsWith("http:") || src.startsWith("https:") || src.startsWith("//")) {
                    throw new IllegalArgumentException(where + " 不允许远程图片：" + src);
                }
                Path image;
                if (src.startsWith("file:")) {
                    image = Path.of(URI.create(src));
                } else {
                    image = Path.of(src);
                    if (!image.isAbsolute()) {
                        image = html.resolveSibling(image);
                    }
                }
                image = WorkspacePathGuard.validatePath(image.toString(), ctx);
                if (!Files.isRegularFile(image)) {
                    throw new IllegalArgumentException(where + " 图片不存在：" + image);
                }
            }
        }
    }

    private String error(String message) {
        try {
            ObjectNode result = objectMapper.createObjectNode();
            result.put("ok", false);
            result.put("error", message);
            return objectMapper.writeValueAsString(result);
        } catch (Exception e) {
            return "{\"ok\":false,\"error\":\"HTML deck render failed\"}";
        }
    }
}
