package com.aiworker.tool.builtin;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.batik.transcoder.TranscoderInput;
import org.apache.batik.transcoder.TranscoderOutput;
import org.apache.batik.transcoder.image.PNGTranscoder;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.lang.Nullable;
import org.springframework.stereotype.Component;
import com.aiworker.tool.document.FilenameSanitizer;
import com.aiworker.tool.document.GeneratedFileCache;
import com.aiworker.tool.document.GeneratedFileLink;
import com.aiworker.tool.document.MarkdownInputResolver;
import com.aiworker.tool.document.MarkdownInputResolver.Resolved;
import com.aiworker.tool.document.MarkdownInputResolver.ResolveException;
import com.aiworker.tool.document.MarkdownPptxRenderer;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Locale;

/**
 * Render a brand-new .pptx deck from Markdown, in-process via Apache POI.
 * The LLM produces a Marp-style markdown body where {@code ---} separates
 * slides, {@code # / ## / ###} is the slide title, and {@code - item} are
 * bullets.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class PptxRenderTool {

    private static final String PPTX_MIME =
            "application/vnd.openxmlformats-officedocument.presentationml.presentation";

    private final MarkdownPptxRenderer renderer;
    private final GeneratedFileCache cache;

    @Tool(description = """
        Render a NEW .pptx slide deck from Markdown and return a one-time download URL.
        Use for creating presentations: pitch decks, project plans, talks, briefings.

        Markdown convention (Marp-style):
          - `---` on its own line separates slides.
          - The first `# / ## / ###` of a slide becomes its title.
          - Lines starting with `-` or `*` become bullet points.
          - `![alt](src)` on its own line embeds an image. `src` may be a local
            file path or a generated-file link returned by ImageGenerateTool /
            HtmlImageRenderTool. Up to 3 images per slide are placed beside the text.
          - Other non-blank lines become plain paragraphs.
          - `<!-- speaker note -->` HTML comments become speaker notes.

        Example:
            # My Presentation

            By Author Name

            ---

            ## Topic 1

            - Point one
            - Point two
            - Point three

            <!-- Remember to mention the timeline here. -->

            ---

            ## Conclusion

            Thanks!

        For markdown bodies larger than ~5 KB, prefer renderPptxFromFile (read
        from disk) — passing huge markdown as a tool argument burns LLM tokens.

        Returns a markdown link the user can click to download the file.
        The link is valid for 10 minutes.
        """)
    public String renderPptx(
            @ToolParam(description = "Slide content in Marp-style Markdown ('---' between slides)")
            String markdown,
            @ToolParam(description = "Output filename without extension, e.g. 'pitch-deck'")
            String filename,
            @ToolParam(description = "Aspect ratio: '16:9' (default, widescreen) or '4:3' (legacy)", required = false)
            String aspectRatio,
            @Nullable ToolContext ctx) {

        if (markdown == null || markdown.isBlank()) {
            return "错误：markdown 参数为空，无法生成演示文稿。";
        }

        String displayName = FilenameSanitizer.sanitize(filename, "presentation", ".pptx") + ".pptx";
        String ratio = resolveRatio(aspectRatio);

        try {
            long t0 = System.currentTimeMillis();
            byte[] bytes = renderer.render(markdown, ratio, imageResolver(ctx));
            log.info("[PptxRender] generated {} ({} bytes, {}ms)",
                    displayName, bytes.length, System.currentTimeMillis() - t0);
            return GeneratedFileLink.resultZh(bytes, displayName, PPTX_MIME, cache, "演示文稿", ctx);
        } catch (Exception e) {
            log.error("[PptxRender] render failed for {}: {}", displayName, e.getMessage(), e);
            return "渲染失败：" + e.getMessage();
        }
    }

    @Tool(description = """
        Render a .pptx deck from a markdown FILE on disk and return a one-time download URL.
        Use this instead of `renderPptx` when the markdown body is large (>5 KB) — the
        LLM does not need to repeat its own previous output as a tool argument.

        Typical workflow:
          1. write_file(path="deck.md", content="# Title\\n\\n---\\n\\n## Topic\\n\\n- ...")
          2. renderPptxFromFile(filePath="deck.md", filename="pitch-deck")
          3. return the download link to the user

        The markdown file is read with UTF-8. Path resolution honors the workspace
        boundary (same rules as read_file / write_file).

        Same supported Marp-style markdown subset as renderPptx (`---` slide breaks,
        `# / ##` titles, `-` / `*` bullets, `![alt](src)` images, `<!-- ... -->` speaker notes).
        """)
    public String renderPptxFromFile(
            @ToolParam(description = "Absolute or workspace-relative path to a markdown file")
            String filePath,
            @ToolParam(description = "Output filename without extension, e.g. 'pitch-deck'")
            String filename,
            @ToolParam(description = "Aspect ratio: '16:9' (default) or '4:3'", required = false)
            String aspectRatio,
            @Nullable ToolContext ctx) {

        Resolved input;
        try {
            input = MarkdownInputResolver.readSingle(filePath);
        } catch (ResolveException e) {
            return "Error: " + e.getMessage();
        }

        String displayName = FilenameSanitizer.sanitize(filename, "presentation", ".pptx") + ".pptx";
        String ratio = resolveRatio(aspectRatio);

        try {
            long t0 = System.currentTimeMillis();
            java.nio.file.Path baseDir = input.sources().isEmpty()
                    ? null : input.sources().get(0).getParent();
            byte[] bytes = renderer.render(input.markdown(), ratio, imageResolver(ctx, baseDir));
            log.info("[PptxRender] generated {} ({} bytes from {} bytes md, {}ms)",
                    displayName, bytes.length, input.totalBytes(),
                    System.currentTimeMillis() - t0);
            return GeneratedFileLink.resultEn(bytes, displayName, PPTX_MIME, cache, "Presentation", 1, ctx);
        } catch (Exception e) {
            log.error("[PptxRender] render failed for {} (source: {}): {}",
                    displayName, input.sources().get(0), e.getMessage(), e);
            return "Render failed: " + e.getMessage();
        }
    }

    /**
     * Resolve Markdown image sources for {@link MarkdownPptxRenderer}.
     * Accepts generated-file links, absolute paths, paths relative to the
     * workspace root, and paths relative to the markdown file's own directory.
     */
    private com.aiworker.tool.document.MarkdownPptxRenderer.ImageResolver imageResolver(ToolContext ctx) {
        return imageResolver(ctx, null);
    }

    private com.aiworker.tool.document.MarkdownPptxRenderer.ImageResolver imageResolver(
            ToolContext ctx, java.nio.file.Path baseDir) {
        return src -> {
            String value = src == null ? "" : src.trim();
            String prefix = com.aiworker.tool.document.GeneratedFileCache.DOWNLOAD_PATH_PREFIX;
            int idx = value.indexOf(prefix);
            if (idx >= 0) {
                String id = value.substring(idx + prefix.length()).split("[?#]", 2)[0];
                var entry = cache.get(id);
                if (entry.isEmpty()) {
                    throw new java.io.IOException("generated image not found: " + id);
                }
                return entry.get().bytes();
            }
            java.nio.file.Path path = resolveImagePath(value, ctx);
            if (path == null && baseDir != null) {
                path = resolveImagePath(baseDir.resolve(value).toString(), ctx);
            }
            if (path == null) {
                throw new java.io.IOException("image not found or outside workspace: " + value);
            }
            byte[] bytes = java.nio.file.Files.readAllBytes(path);
            if (value.toLowerCase(Locale.ROOT).endsWith(".svg")) {
                bytes = svgToPng(bytes);
            }
            return bytes;
        };
    }

    private static java.nio.file.Path resolveImagePath(String value, ToolContext ctx) {
        try {
            java.nio.file.Path path = com.aiworker.tool.guard.WorkspacePathGuard.validatePath(value, ctx);
            return java.nio.file.Files.isRegularFile(path) ? path : null;
        } catch (Exception e) {
            return null;
        }
    }

    /** OOXML cannot embed SVG directly; rasterize it like the DOCX renderer does. */
    private static byte[] svgToPng(byte[] svgBytes) throws IOException {
        PNGTranscoder transcoder = new PNGTranscoder();
        transcoder.addTranscodingHint(PNGTranscoder.KEY_WIDTH, 1400f);
        TranscoderInput input = new TranscoderInput(new ByteArrayInputStream(svgBytes));
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        try {
            transcoder.transcode(input, new TranscoderOutput(output));
        } catch (Exception e) {
            throw new IOException("SVG transcode failed: " + e.getMessage(), e);
        }
        return output.toByteArray();
    }

    private static String resolveRatio(String aspectRatio) {
        return (aspectRatio == null || aspectRatio.isBlank()) ? "16:9" : aspectRatio.trim();
    }
}
