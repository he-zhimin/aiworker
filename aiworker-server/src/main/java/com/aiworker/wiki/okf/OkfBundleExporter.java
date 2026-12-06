package com.aiworker.wiki.okf;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import com.aiworker.wiki.WikiProperties;
import com.aiworker.wiki.dto.PageCitationWithRaw;
import com.aiworker.wiki.model.WikiKnowledgeBaseEntity;
import com.aiworker.wiki.model.WikiPageEntity;
import com.aiworker.wiki.repository.WikiPageCitationMapper;
import com.aiworker.wiki.service.WikiKnowledgeBaseService;
import com.aiworker.wiki.service.WikiPageService;
import com.aiworker.wiki.service.WikiScaffoldService;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * Exports a knowledge base as an OKF concept bundle:
 * {@code index.md}, {@code log.md} and one Markdown file per wiki page.
 *
 * <p>Pure read-side projection — it never writes to wiki tables and can be
 * invoked ad hoc from the admin UI.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class OkfBundleExporter {

    private static final Pattern WIKILINK = Pattern.compile("\\[\\[([^\\]]+?)]]");
    private static final Pattern CROSS_KB = Pattern.compile("^(\\d+)/(.+)$");

    private final WikiKnowledgeBaseService kbService;
    private final WikiPageService pageService;
    private final WikiPageCitationMapper citationMapper;
    private final OkfTypeMapper typeMapper;
    private final WikiProperties properties;
    private final ObjectMapper objectMapper;

    /** A rendered bundle: relative path → UTF-8 markdown content. */
    public record Bundle(Map<String, String> files) {
    }

    /** Build the bundle without zipping (useful for tests and preview). */
    public Bundle build(Long kbId) {
        WikiKnowledgeBaseEntity kb = kbService.getById(kbId);
        if (kb == null) {
            throw new IllegalArgumentException("Knowledge base not found: " + kbId);
        }

        List<WikiPageEntity> pages = pageService.listByKbIdWithContent(kbId).stream()
                .filter(page -> page.getSlug() != null && !page.getSlug().isBlank())
                .filter(page -> page.getArchived() == null || page.getArchived() != 1)
                .filter(page -> !WikiScaffoldService.SYSTEM_PAGE_TYPE.equals(page.getPageType()))
                .sorted(Comparator.comparing(WikiPageEntity::getTitle,
                        Comparator.nullsLast(String::compareToIgnoreCase)))
                .toList();

        int maxPages = properties.getOkf() != null ? properties.getOkf().getMaxExportPages() : 2000;
        if (maxPages > 0 && pages.size() > maxPages) {
            pages = pages.subList(0, maxPages);
            log.info("[OKF] Export truncated to {} pages for kb={}", maxPages, kbId);
        }

        List<Entry> entries = new ArrayList<>();
        for (WikiPageEntity page : pages) {
            OkfConceptType type = typeMapper.resolveOkfType(kbId, page);
            String conceptId = typeMapper.conceptId(type, OkfMarkdown.safeSegment(page.getSlug()));
            entries.add(new Entry(page, type, conceptId));
        }

        Map<String, Entry> resolvable = buildResolvableIndex(entries);
        Map<String, String> files = new LinkedHashMap<>();
        for (Entry entry : entries) {
            files.put(entry.conceptId + ".md", renderConcept(kbId, entry, resolvable));
        }
        files.put("index.md", renderIndex(kb, entries));
        files.put("log.md", renderLog(entries));
        return new Bundle(files);
    }

    /** Build and ZIP the bundle. */
    public byte[] exportZip(Long kbId) {
        Bundle bundle = build(kbId);
        try (ByteArrayOutputStream out = new ByteArrayOutputStream();
             ZipOutputStream zip = new ZipOutputStream(out, StandardCharsets.UTF_8)) {
            for (Map.Entry<String, String> file : bundle.files().entrySet()) {
                zip.putNextEntry(new ZipEntry(file.getKey()));
                zip.write(file.getValue().getBytes(StandardCharsets.UTF_8));
                zip.closeEntry();
            }
            zip.finish();
            return out.toByteArray();
        } catch (Exception e) {
            throw new IllegalStateException("Failed to build OKF bundle for kb " + kbId, e);
        }
    }

    private record Entry(WikiPageEntity page, OkfConceptType type, String conceptId) {
        String slug() {
            return OkfMarkdown.slugOf(conceptId);
        }
    }

    private Map<String, Entry> buildResolvableIndex(List<Entry> entries) {
        Map<String, Entry> index = new LinkedHashMap<>();
        for (Entry entry : entries) {
            putKey(index, entry.page().getSlug(), entry);
            putKey(index, entry.page().getTitle(), entry);
            for (String alias : parseJsonArray(entry.page().getAliases())) {
                putKey(index, alias, entry);
            }
        }
        return index;
    }

    private void putKey(Map<String, Entry> index, String key, Entry entry) {
        if (key != null && !key.isBlank()) {
            index.putIfAbsent(key.trim().toLowerCase(Locale.ROOT), entry);
        }
    }

    private String renderConcept(Long kbId, Entry entry, Map<String, Entry> resolvable) {
        WikiPageEntity page = entry.page();
        String summary = firstNonBlank(page.getSummary(), page.getTitle(), entry.type().wireName());
        String content = convertWikilinks(page.getContent(), resolvable, kbId);

        Map<String, Object> frontmatter = new LinkedHashMap<>();
        frontmatter.put("type", entry.type.wireName());
        frontmatter.put("title", firstNonBlank(page.getTitle(), entry.slug()));
        frontmatter.put("description", summary);
        frontmatter.put("resource", "aiworker://wiki/knowledge-bases/" + kbId + "/pages/" + page.getSlug());
        List<String> tags = new ArrayList<>();
        tags.add("wiki");
        if (page.getPageType() != null && !page.getPageType().isBlank()) {
            tags.add(page.getPageType());
        }
        frontmatter.put("tags", tags);
        if (page.getUpdateTime() != null) {
            frontmatter.put("timestamp", page.getUpdateTime().toString());
        }
        List<String> aliases = parseJsonArray(page.getAliases());
        if (!aliases.isEmpty()) {
            frontmatter.put("aliases", aliases);
        }

        List<String> citations = buildCitations(kbId, page);
        StringBuilder body = new StringBuilder();
        body.append("# Summary\n\n").append(summary).append("\n\n");
        body.append("# Content\n\n").append(content == null ? "" : content.strip()).append("\n\n");
        body.append("# Citations\n\n");
        if (citations.isEmpty()) {
            body.append("_No cited source chunks._\n");
        } else {
            for (int i = 0; i < citations.size(); i++) {
                body.append('[').append(i + 1).append("] ").append(citations.get(i)).append('\n');
            }
        }
        return OkfMarkdown.render(frontmatter, body.toString());
    }

    private List<String> buildCitations(Long kbId, WikiPageEntity page) {
        List<String> lines = new ArrayList<>();
        if (page.getId() != null) {
            try {
                List<PageCitationWithRaw> rows = citationMapper.listWithRawByPageId(page.getId());
                for (PageCitationWithRaw row : rows) {
                    if (row.rawId() == null) {
                        continue;
                    }
                    String label = firstNonBlank(row.rawTitle(), "Source document");
                    String target = "aiworker://wiki/knowledge-bases/" + kbId + "/raw/" + row.rawId()
                            + (row.chunkId() != null ? "#chunk=" + row.chunkId() : "");
                    lines.add("[" + label + "](" + target + ")");
                }
            } catch (Exception e) {
                log.debug("[OKF] Citation lookup failed for page {}: {}", page.getId(), e.getMessage());
            }
        }
        if (lines.isEmpty()) {
            for (String rawId : parseJsonArray(page.getSourceRawIds())) {
                lines.add("[Source document](aiworker://wiki/knowledge-bases/" + kbId + "/raw/" + rawId + ")");
            }
        }
        return lines;
    }

    private String convertWikilinks(String content, Map<String, Entry> resolvable, Long kbId) {
        if (content == null || content.isBlank()) {
            return "";
        }
        Matcher matcher = WIKILINK.matcher(content);
        StringBuilder out = new StringBuilder();
        while (matcher.find()) {
            String raw = matcher.group(1).trim();
            int pipe = raw.indexOf('|');
            String target = (pipe >= 0 ? raw.substring(0, pipe) : raw).trim();
            String label = (pipe >= 0 ? raw.substring(pipe + 1) : raw).trim();
            String replacement;
            Matcher crossKb = CROSS_KB.matcher(target);
            if (crossKb.matches()) {
                replacement = "[" + label + "](aiworker://wiki/knowledge-bases/"
                        + crossKb.group(1) + "/pages/" + crossKb.group(2) + ")";
            } else {
                Entry resolved = resolvable.get(target.toLowerCase(Locale.ROOT));
                if (resolved != null) {
                    String display = label;
                    if (pipe < 0) {
                        display = firstNonBlank(resolved.page().getTitle(), label);
                    }
                    replacement = "[" + display + "](" + resolved.conceptId + ".md)";
                } else {
                    replacement = label;
                }
            }
            matcher.appendReplacement(out, Matcher.quoteReplacement(replacement));
        }
        matcher.appendTail(out);
        return out.toString();
    }

    private String renderIndex(WikiKnowledgeBaseEntity kb, List<Entry> entries) {
        Map<String, List<Entry>> groups = new LinkedHashMap<>();
        for (OkfConceptType type : OkfConceptType.values()) {
            groups.put(type.wireName(), new ArrayList<>());
        }
        for (Entry entry : entries) {
            groups.computeIfAbsent(entry.type.wireName(), key -> new ArrayList<>()).add(entry);
        }

        StringBuilder sb = new StringBuilder();
        sb.append("---\n");
        sb.append("okf_version: \"").append(OkfMarkdown.OKF_VERSION).append("\"\n");
        sb.append("title: \"").append(escape(kb.getName())).append("\"\n");
        sb.append("description: \"").append(escape(firstNonBlank(kb.getDescription(), ""))).append("\"\n");
        sb.append("---\n\n");
        for (Map.Entry<String, List<Entry>> group : groups.entrySet()) {
            if (group.getValue().isEmpty()) {
                continue;
            }
            sb.append("# ").append(group.getKey()).append("\n\n");
            group.getValue().stream()
                    .sorted(Comparator.comparing(entry -> entry.conceptId))
                    .forEach(entry -> sb.append("* [")
                            .append(firstNonBlank(entry.page().getTitle(), entry.slug()))
                            .append("](").append(entry.conceptId).append(".md) - ")
                            .append(firstNonBlank(entry.page().getSummary(), ""))
                            .append('\n'));
            sb.append('\n');
        }
        return sb.toString();
    }

    private String renderLog(List<Entry> entries) {
        Map<LocalDate, List<Entry>> byDate = new TreeMap<>(Comparator.reverseOrder());
        for (Entry entry : entries) {
            LocalDate date = entry.page().getUpdateTime() != null
                    ? entry.page().getUpdateTime().toLocalDate()
                    : LocalDate.now();
            byDate.computeIfAbsent(date, key -> new ArrayList<>()).add(entry);
        }
        StringBuilder sb = new StringBuilder("# Knowledge Bundle Update Log\n\n");
        for (Map.Entry<LocalDate, List<Entry>> group : byDate.entrySet()) {
            sb.append("## ").append(group.getKey()).append("\n\n");
            group.getValue().stream()
                    .sorted(Comparator.comparing(entry -> entry.conceptId))
                    .forEach(entry -> sb.append("* **Update**: Maintained [")
                            .append(firstNonBlank(entry.page().getTitle(), entry.slug()))
                            .append("](").append(entry.conceptId).append(".md).\n"));
            sb.append('\n');
        }
        return sb.toString();
    }

    private List<String> parseJsonArray(String json) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        try {
            return objectMapper.readValue(json, new TypeReference<List<String>>() {
            });
        } catch (Exception e) {
            return List.of();
        }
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

    private static String escape(String value) {
        return value == null ? "" : value.replace("\\", "\\\\").replace("\"", "\\\"");
    }
}