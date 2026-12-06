package com.aiworker.tool.document;

import lombok.extern.slf4j.Slf4j;
import org.apache.poi.sl.usermodel.PictureData.PictureType;
import org.apache.poi.xslf.usermodel.XMLSlideShow;
import org.apache.poi.xslf.usermodel.XSLFPictureShape;
import org.apache.poi.xslf.usermodel.XSLFSlide;
import org.apache.poi.xslf.usermodel.XSLFTextBox;
import org.apache.poi.xslf.usermodel.XSLFTextParagraph;
import org.apache.poi.xslf.usermodel.XSLFTextRun;
import org.springframework.stereotype.Component;

import javax.imageio.ImageIO;
import java.awt.Dimension;
import java.awt.Rectangle;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Function;
import java.util.regex.Pattern;

/**
 * Render a Markdown string into a PowerPoint .pptx byte array using Apache POI.
 *
 * <p>Convention (Marp-compatible subset):
 * <ul>
 *   <li>{@code ---} on its own line separates slides.</li>
 *   <li>The first {@code # / ## / ###} of a slide becomes the slide title.</li>
 *   <li>Lines starting with {@code - } or {@code * } become bullets.</li>
 *   <li>{@code ![alt](src)} on its own line embeds an image (local file path or
 *       generated-file link); up to 3 images per slide are placed beside the text.</li>
 *   <li>Other non-blank lines become plain paragraphs.</li>
 *   <li>{@code <!-- ... -->} HTML comments become speaker notes.</li>
 * </ul>
 *
 * <p>Page size: 16:9 widescreen by default (960pt x 540pt). Pass
 * {@code "4:3"} or {@code "STANDARD"} to {@link #render(String, String)} for
 * legacy 4:3 (720pt x 540pt). Image sources are resolved by an
 * {@link ImageResolver}; the default resolver reads local files relative to
 * the process working directory.
 */
@Slf4j
@Component
public class MarkdownPptxRenderer {

    /** {@code ---} alone on a line separates slides (Marp / commonmark thematic break). */
    private static final Pattern SLIDE_BREAK = Pattern.compile("^-{3,}\\s*$");

    /** {@code # / ## / ###} title at the start of a slide. */
    private static final Pattern HEADING = Pattern.compile("^(#{1,3})\\s+(.+)$");

    /** Bullet item: {@code - foo} or {@code * foo}. */
    private static final Pattern BULLET = Pattern.compile("^\\s*[-*]\\s+(.*)$");

    /** Speaker note marker: {@code <!-- text -->}. */
    private static final Pattern SPEAKER_NOTE = Pattern.compile("^<!--\\s*(.*?)\\s*-->\\s*$");

    /** Image line: {@code ![alt](src)} — src is passed to the ImageResolver. */
    private static final Pattern IMAGE = Pattern.compile("^!\\[([^\\]]*)\\]\\(([^)\\s]+)\\)\\s*$");

    private static final int MAX_IMAGES_PER_SLIDE = 3;

    private static final double TITLE_FONT_SIZE = 32.0;
    private static final double BULLET_FONT_SIZE = 20.0;
    private static final double PARAGRAPH_FONT_SIZE = 18.0;

    /** Resolves a Markdown image source into raw image bytes. */
    @FunctionalInterface
    public interface ImageResolver {
        byte[] resolve(String src) throws Exception;
    }

    public byte[] render(String markdown, String aspectRatio) throws IOException {
        return render(markdown, aspectRatio, MarkdownPptxRenderer::resolveLocalImage);
    }

    public byte[] render(String markdown, String aspectRatio, ImageResolver imageResolver) throws IOException {
        if (markdown == null) markdown = "";

        try (XMLSlideShow ppt = new XMLSlideShow();
             ByteArrayOutputStream baos = new ByteArrayOutputStream()) {

            ppt.setPageSize(resolvePageSize(aspectRatio));

            List<SlideSpec> slides = parseSlides(markdown);
            if (slides.isEmpty()) {
                // Always produce at least one slide so the file is openable.
                slides.add(new SlideSpec(null, List.of(), null));
            }

            int width = (int) ppt.getPageSize().getWidth();
            int height = (int) ppt.getPageSize().getHeight();
            for (SlideSpec spec : slides) {
                writeSlide(ppt, spec, width, height, imageResolver);
            }

            ppt.write(baos);
            return baos.toByteArray();
        }
    }

    private static byte[] resolveLocalImage(String src) throws IOException {
        Path path = Paths.get(src);
        if (!path.isAbsolute()) path = Paths.get(".").resolve(src).normalize();
        return Files.readAllBytes(path);
    }

    private record SlideSpec(String title, List<BodyLine> body, String speakerNote) {}

    private record BodyLine(boolean bullet, String text, String imageSrc, String imageAlt) {
        static BodyLine text(boolean bullet, String text) {
            return new BodyLine(bullet, text, null, null);
        }

        static BodyLine image(String src, String alt) {
            return new BodyLine(false, alt, src, alt == null || alt.isBlank() ? "image" : alt);
        }

        boolean isImage() {
            return imageSrc != null;
        }
    }

    private List<SlideSpec> parseSlides(String markdown) {
        List<SlideSpec> result = new ArrayList<>();
        String[] lines = markdown.split("\\R", -1);

        String currentTitle = null;
        List<BodyLine> currentBody = new ArrayList<>();
        StringBuilder currentNote = new StringBuilder();

        for (String rawLine : lines) {
            String line = rawLine.strip();
            if (SLIDE_BREAK.matcher(line).matches()) {
                if (currentTitle != null || !currentBody.isEmpty() || currentNote.length() > 0) {
                    result.add(new SlideSpec(
                            currentTitle, currentBody,
                            currentNote.length() == 0 ? null : currentNote.toString().strip()));
                }
                currentTitle = null;
                currentBody = new ArrayList<>();
                currentNote = new StringBuilder();
                continue;
            }

            var noteMatch = SPEAKER_NOTE.matcher(line);
            if (noteMatch.matches()) {
                if (currentNote.length() > 0) currentNote.append('\n');
                currentNote.append(noteMatch.group(1));
                continue;
            }

            var imageMatch = IMAGE.matcher(line);
            if (imageMatch.matches()) {
                currentBody.add(BodyLine.image(imageMatch.group(2).strip(), imageMatch.group(1).strip()));
                continue;
            }

            if (line.isEmpty()) {
                if (!currentBody.isEmpty()) {
                    currentBody.add(BodyLine.text(false, ""));
                }
                continue;
            }

            var headingMatch = HEADING.matcher(line);
            if (headingMatch.matches() && currentTitle == null && currentBody.isEmpty()) {
                currentTitle = headingMatch.group(2).strip();
                continue;
            }

            var bulletMatch = BULLET.matcher(line);
            if (bulletMatch.matches()) {
                currentBody.add(BodyLine.text(true, bulletMatch.group(1).strip()));
                continue;
            }

            currentBody.add(BodyLine.text(false, line));
        }

        if (currentTitle != null || !currentBody.isEmpty() || currentNote.length() > 0) {
            result.add(new SlideSpec(
                    currentTitle, currentBody,
                    currentNote.length() == 0 ? null : currentNote.toString().strip()));
        }
        return result;
    }

    private void writeSlide(XMLSlideShow ppt, SlideSpec spec, int slideW, int slideH,
                            ImageResolver imageResolver) {
        XSLFSlide slide = ppt.createSlide();

        int margin = 48;
        int titleY = 36;
        int titleH = spec.title() != null ? 80 : 0;
        int bodyY = titleY + (titleH > 0 ? titleH + 12 : 0);
        int bodyH = slideH - bodyY - margin;

        if (spec.title() != null) {
            XSLFTextBox titleBox = slide.createTextBox();
            titleBox.setAnchor(new Rectangle(margin, titleY, slideW - margin * 2, titleH));
            // POI creates text boxes with one empty paragraph + run; reuse it for the title.
            XSLFTextParagraph titleP = titleBox.getTextParagraphs().get(0);
            XSLFTextRun titleR = titleP.getTextRuns().isEmpty()
                    ? titleP.addNewTextRun()
                    : titleP.getTextRuns().get(0);
            titleR.setText(spec.title());
            titleR.setFontSize(TITLE_FONT_SIZE);
            titleR.setBold(true);
        }

        List<BodyLine> textLines = spec.body().stream().filter(bl -> !bl.isImage()).toList();
        List<BodyLine> imageLines = spec.body().stream().filter(BodyLine::isImage).toList();

        XSLFTextBox bodyBox = null;
        if (!textLines.isEmpty()) {
            bodyBox = slide.createTextBox();
            int textW = imageLines.isEmpty()
                    ? slideW - margin * 2 - 12
                    : (int) ((slideW - margin * 2) * 0.55) - 12;
            bodyBox.setAnchor(new Rectangle(margin + 12, bodyY, textW, bodyH));
            // Drop the default empty paragraph so our first body line lines up at the top.
            bodyBox.clearText();

            for (BodyLine bl : textLines) {
                XSLFTextParagraph p = bodyBox.addNewTextParagraph();
                if (bl.bullet()) {
                    p.setBullet(true);
                    p.setIndentLevel(0);
                }
                XSLFTextRun r = p.addNewTextRun();
                r.setText(bl.text());
                r.setFontSize(bl.bullet() ? BULLET_FONT_SIZE : PARAGRAPH_FONT_SIZE);
            }
        }

        if (!imageLines.isEmpty()) {
            int areaX = margin + (imageLines.isEmpty() ? 0 : (int) ((slideW - margin * 2) * 0.55) + 24);
            int areaW = slideW - margin - areaX;
            int count = Math.min(imageLines.size(), MAX_IMAGES_PER_SLIDE);
            int slotH = areaW <= 0 ? 0 : (bodyH - (count - 1) * 16) / count;
            List<String> failures = new ArrayList<>();

            for (int i = 0; i < count; i++) {
                BodyLine image = imageLines.get(i);
                try {
                    byte[] bytes = imageResolver.resolve(image.imageSrc());
                    if (bytes == null || bytes.length == 0) throw new IOException("empty image bytes");
                    PictureType type = pictureType(image.imageSrc(), bytes);
                    var pic = ppt.addPicture(bytes, type);
                    XSLFPictureShape shape = slide.createPicture(pic);
                    shape.setAnchor(fitRect(bytes, areaX, bodyY + i * (slotH + 16), areaW, Math.max(slotH, 1)));
                } catch (Exception e) {
                    log.warn("[MarkdownPptxRenderer] could not embed image {}: {}", image.imageSrc(), e.toString());
                    failures.add("[图片加载失败: " + image.imageAlt() + "]");
                }
            }

            if (!failures.isEmpty() && bodyBox != null) {
                for (String failure : failures) {
                    bodyBox.addNewTextParagraph().addNewTextRun().setText(failure);
                }
            }
        }

        if (spec.speakerNote() != null && !spec.speakerNote().isBlank()) {
            try {
                slide.getNotes().getPlaceholder(0).setText(spec.speakerNote());
            } catch (Exception e) {
                log.debug("Failed to attach speaker note: {}", e.getMessage());
            }
        }
    }

    private static PictureType pictureType(String src, byte[] bytes) {
        String lower = src == null ? "" : src.toLowerCase(Locale.ROOT);
        if (lower.endsWith(".jpg") || lower.endsWith(".jpeg")) return PictureType.JPEG;
        if (lower.endsWith(".gif")) return PictureType.GIF;
        if (lower.endsWith(".bmp")) return PictureType.BMP;
        if (lower.endsWith(".png")) return PictureType.PNG;
        if (bytes.length > 3 && bytes[0] == (byte) 0xFF && bytes[1] == (byte) 0xD8) return PictureType.JPEG;
        if (bytes.length > 3 && bytes[0] == 'G' && bytes[1] == 'I' && bytes[2] == 'F') return PictureType.GIF;
        if (bytes.length > 3 && bytes[0] == 'B' && bytes[1] == 'M') return PictureType.BMP;
        return PictureType.PNG;
    }

    private static Rectangle fitRect(byte[] bytes, int areaX, int areaY, int areaW, int areaH) {
        try {
            BufferedImage img = ImageIO.read(new ByteArrayInputStream(bytes));
            if (img != null && img.getWidth() > 0 && img.getHeight() > 0) {
                double scale = Math.min((double) areaW / img.getWidth(), (double) areaH / img.getHeight());
                int w = Math.max(1, (int) (img.getWidth() * scale));
                int h = Math.max(1, (int) (img.getHeight() * scale));
                return new Rectangle(areaX + (areaW - w) / 2, areaY + (areaH - h) / 2, w, h);
            }
        } catch (Exception ignored) {
            // Fall through to the full-area rectangle.
        }
        return new Rectangle(areaX, areaY, Math.max(1, areaW), Math.max(1, areaH));
    }

    /**
     * Resolve a user-supplied aspect-ratio string to a POI {@link Dimension}
     * in points. The default (and value for any unrecognized input) is 16:9.
     */
    private Dimension resolvePageSize(String aspectRatio) {
        if (aspectRatio == null) return new Dimension(960, 540);
        String normalized = aspectRatio.trim().toUpperCase(Locale.ROOT);
        return switch (normalized) {
            case "4:3", "STANDARD" -> new Dimension(720, 540);
            case "16:9", "WIDE", "WIDESCREEN", "" -> new Dimension(960, 540);
            default -> new Dimension(960, 540);
        };
    }
}
