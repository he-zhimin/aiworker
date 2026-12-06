package com.aiworker.wiki.okf;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import com.aiworker.wiki.WikiProperties;
import com.aiworker.wiki.model.WikiPageEntity;
import com.aiworker.wiki.model.WikiRawMaterialEntity;
import com.aiworker.wiki.okf.dto.OkfImportResult;
import com.aiworker.wiki.profile.WikiPageTypeProfileService;
import com.aiworker.wiki.service.WikiPageService;
import com.aiworker.wiki.service.WikiRawMaterialService;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Imports an OKF concept bundle (ZIP or single Markdown file) directly into
 * wiki pages.
 *
 * <p>Import is intentionally not routed through the LLM ingestion pipeline:
 * the bundle is already structured, and rewriting it would break the
 * round-trip guarantee. Each concept creates a provenance raw material (or
 * reuses one with identical content) so citations and the raw-material panel
 * stay coherent.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class OkfBundleImporter {

    private static final Pattern CONTENT_SECTION = Pattern.compile(
            "(?im)^#\\s+content\\s*$");
    private static final long MAX_UNCOMPRESSED_BYTES = 64L * 1024 * 1024;
    private static final int MAX_ENTRIES = 5000;

    private final WikiPageService pageService;
    private final WikiRawMaterialService rawService;
    private final OkfTypeMapper typeMapper;
    private final WikiPageTypeProfileService profileService;
    private final WikiProperties properties;

    public OkfImportResult importBundle(Long kbId, String filename, byte[] content) {
        List<RawConcept> concepts;
        try {
            concepts = parse(filename, content);
        } catch (Exception e) {
            return new OkfImportResult(0, 0, 0, 0, List.of(),
                    List.of("Bundle parse failed: " + e.getMessage()));
        }
        int max = properties.getOkf() != null ? properties.getOkf().getMaxExportPages() : 2000;
        if (max > 0 && concepts.size() > max) {
            concepts = concepts.subList(0, max);
        }

        int created = 0;
        int updated = 0;
        int skipped = 0;
        List<String> conceptIds = new ArrayList<>();
        List<String> errors = new ArrayList<>();

        for (RawConcept concept : concepts) {
            try {
                boolean wasCreated = importOne(kbId, concept);
                if (wasCreated) {
                    created++;
                } else {
                    updated++;
                }
                conceptIds.add(concept.conceptId());
            } catch (Exception e) {
                skipped++;
                errors.add(concept.conceptId() + ": " + e.getMessage());
                log.warn("[OKF] Concept import failed kb={} concept={}: {}",
                        kbId, concept.conceptId(), e.getMessage());
            }
        }
        // Pages are created one by one; links to pages created later were
        // temporarily marked broken. A whole-KB second pass repairs them.
        try {
            pageService.recomputeLinks(kbId);
        } catch (Exception e) {
            log.warn("[OKF] Link recompute after import failed kb={}: {}", kbId, e.getMessage());
        }
        return new OkfImportResult(concepts.size(), created, updated, skipped, conceptIds, errors);
    }

    /** @return true when a page was created, false when an existing page was updated. */
    private boolean importOne(Long kbId, RawConcept concept) {
        String slug = OkfMarkdown.slugOf(concept.conceptId());
        if (slug.isBlank()) {
            throw new IllegalArgumentException("concept id has no slug");
        }
        OkfMarkdown.Parsed parsed = OkfMarkdown.parse(concept.conceptId(), concept.contentMd());
        String title = firstNonBlank(parsed.title(), slug);
        String description = firstNonBlank(parsed.description(), firstParagraph(parsed.body()));
        String body = contentSection(parsed.body());
        OkfConceptType type = firstNonNull(OkfConceptType.fromWire(parsed.type()), OkfConceptType.TOPIC);
        String pageType = typeMapper.toPageType(type);
        String layer = profileService.resolveLayer(kbId, pageType);
        String metadata = typeMapper.buildImportMetadata(type, concept.conceptId(), parsed.frontmatter());

        WikiRawMaterialEntity raw = rawService.addAgentAuthored(kbId, title, concept.contentMd());
        rawService.updateExtractedText(raw.getId(), concept.contentMd());
        rawService.updateProcessingStatus(raw.getId(), "completed", null);

        WikiPageEntity existing = pageService.getBySlug(kbId, slug);
        if (existing == null) {
            existing = pageService.findByCanonicalSlug(kbId, slug);
        }

        boolean created;
        if (existing == null) {
            WikiPageEntity page = pageService.createPage(
                    kbId, slug, title, body, description,
                    "[" + raw.getId() + "]", pageType);
            pageService.updatePageType(page.getId(), pageType, layer);
            pageService.applyMetadata(page.getId(), metadata, "ok", null, null);
            pageService.setAliases(page.getId(), aliases(parsed));
            pageService.markImported(page.getId());
            created = true;
        } else {
            pageService.updatePageManually(kbId, existing.getSlug(), body, description);
            pageService.updatePageType(existing.getId(), pageType, layer);
            pageService.applyMetadata(existing.getId(), metadata, "ok", null, null);
            pageService.setAliases(existing.getId(), aliases(parsed));
            pageService.markImported(existing.getId());
            created = false;
        }
        return created;
    }

    /** A concept as parsed from the uploaded bundle. */
    public record RawConcept(String conceptId, String contentMd) {
    }

    /** Parse a ZIP or single Markdown concept file. */
    public List<RawConcept> parse(String filename, byte[] content) throws Exception {
        if (content == null || content.length == 0) {
            throw new IllegalArgumentException("empty upload");
        }
        String lower = filename == null ? "" : filename.toLowerCase(Locale.ROOT);
        if (lower.endsWith(".zip")) {
            return parseZip(content);
        }
        if (lower.endsWith(".md") || lower.endsWith(".markdown")) {
            String conceptId = OkfMarkdown.normalizeConceptId(stripExtension(filename));
            return List.of(new RawConcept(conceptId, decode(content)));
        }
        throw new IllegalArgumentException("only .zip or .md OKF bundles are supported");
    }

    private List<RawConcept> parseZip(byte[] content) throws Exception {
        List<RawConcept> concepts = new ArrayList<>();
        long total = 0;
        int entries = 0;
        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(content),
                StandardCharsets.UTF_8)) {
            ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null) {
                if (entry.isDirectory()) {
                    continue;
                }
                String name = entry.getName().replace('\\', '/');
                String base = name.substring(name.lastIndexOf('/') + 1).toLowerCase(Locale.ROOT);
                if (!base.endsWith(".md") || base.equals("index.md") || base.equals("log.md")) {
                    continue;
                }
                if (++entries > MAX_ENTRIES) {
                    throw new IllegalArgumentException("bundle has too many entries");
                }
                ByteArrayOutputStream buffer = new ByteArrayOutputStream();
                byte[] chunk = new byte[8192];
                int read;
                while ((read = zip.read(chunk)) != -1) {
                    total += read;
                    if (total > MAX_UNCOMPRESSED_BYTES) {
                        throw new IllegalArgumentException("bundle expands beyond the size limit");
                    }
                    buffer.write(chunk, 0, read);
                }
                String conceptId = OkfMarkdown.normalizeConceptId(stripExtension(name));
                concepts.add(new RawConcept(conceptId, decode(buffer.toByteArray())));
            }
        }
        return concepts;
    }

    private String contentSection(String body) {
        if (body == null || body.isBlank()) {
            return "";
        }
        Matcher matcher = CONTENT_SECTION.matcher(body);
        if (!matcher.find()) {
            return body.strip();
        }
        String section = body.substring(matcher.end());
        Matcher nextHeading = Pattern.compile("(?m)^#\\s+").matcher(section);
        if (nextHeading.find()) {
            section = section.substring(0, nextHeading.start());
        }
        return section.strip();
    }

    private List<String> aliases(OkfMarkdown.Parsed parsed) {
        Map<String, String> unique = new LinkedHashMap<>();
        for (String alias : parsed.stringList("aliases")) {
            if (alias == null || alias.isBlank()) {
                continue;
            }
            String trimmed = alias.trim();
            unique.putIfAbsent(trimmed.toLowerCase(Locale.ROOT), trimmed);
        }
        return new ArrayList<>(unique.values());
    }

    private String firstParagraph(String body) {
        if (body == null || body.isBlank()) {
            return "";
        }
        for (String line : body.split("\n")) {
            String trimmed = line.strip();
            if (!trimmed.isEmpty() && !trimmed.startsWith("#")) {
                return trimmed.length() > 300 ? trimmed.substring(0, 300) + "..." : trimmed;
            }
        }
        return "";
    }

    private static String stripExtension(String name) {
        String base = name == null ? "" : name;
        int dot = base.lastIndexOf('.');
        return dot > 0 ? base.substring(0, dot) : base;
    }

    private static String decode(byte[] bytes) {
        String text;
        var utf8 = StandardCharsets.UTF_8.newDecoder();
        try {
            text = utf8.decode(java.nio.ByteBuffer.wrap(bytes)).toString();
        } catch (Exception ignored) {
            try {
                text = new String(bytes, "GB18030");
            } catch (Exception fallback) {
                text = new String(bytes, StandardCharsets.UTF_8);
            }
        }
        // Windows editors frequently prepend a UTF-8 BOM; leaving it in place
        // makes the frontmatter fence ({@code ---}) invisible to the parser.
        if (!text.isEmpty() && text.charAt(0) == '\uFEFF') {
            text = text.substring(1);
        }
        return text;
    }

    private static String firstNonBlank(String... values) {
        if (values != null) {
            for (String value : values) {
                if (value != null && !value.isBlank()) {
                    return value;
                }
            }
        }
        return "";
    }

    private static <T> T firstNonNull(T first, T fallback) {
        return first != null ? first : fallback;
    }
}