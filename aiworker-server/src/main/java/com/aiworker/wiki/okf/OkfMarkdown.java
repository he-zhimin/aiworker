package com.aiworker.wiki.okf;

import org.yaml.snakeyaml.Yaml;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Stateless OKF Markdown helpers: frontmatter parsing/rendering, concept id
 * normalisation and citation extraction. Deliberately dependency-free so the
 * importer can parse untrusted bundles without touching wiki tables.
 */
public final class OkfMarkdown {

    public static final String OKF_VERSION = "0.1";

    private static final Pattern FRONTMATTER = Pattern.compile(
            "^---\\s*\\n(.*?)\\n---\\s*\\n?(.*)$", Pattern.DOTALL);
    private static final Pattern MARKDOWN_LINK = Pattern.compile("\\[([^\\]]+)]\\(([^)]+)\\)");
    private static final Pattern CITATIONS_HEADING = Pattern.compile(
            "(?im)^#\\s+citations\\s*$");
    private static final Pattern SAFE_SEGMENT = Pattern.compile("[^a-z0-9\\u4e00-\\u9fff]+");

    private OkfMarkdown() {
    }

    /** Parsed concept file: frontmatter map, body without frontmatter. */
    public record Parsed(String conceptId, Map<String, Object> frontmatter, String body) {
        public String type() {
            Object value = frontmatter.get("type");
            return value == null ? null : String.valueOf(value).trim();
        }

        public String title() {
            Object value = frontmatter.get("title");
            return value == null ? null : String.valueOf(value).trim();
        }

        public String description() {
            Object value = frontmatter.get("description");
            return value == null ? null : String.valueOf(value).trim();
        }

        public List<String> stringList(String key) {
            Object value = frontmatter.get(key);
            return toStringList(value);
        }
    }

    /** Parse {@code ---} frontmatter + body. Never throws on malformed YAML. */
    @SuppressWarnings("unchecked")
    public static Parsed parse(String conceptId, String content) {
        String text = content == null ? "" : content.replace("\r\n", "\n").replace("\r", "\n").strip();
        if (!text.isEmpty() && text.charAt(0) == '\uFEFF') {
            text = text.substring(1).strip();
        }
        Map<String, Object> frontmatter = new LinkedHashMap<>();
        String body = text;
        Matcher matcher = FRONTMATTER.matcher(text);
        if (matcher.matches()) {
            String raw = matcher.group(1);
            body = matcher.group(2);
            try {
                Object parsed = new Yaml().load(raw);
                if (parsed instanceof Map<?, ?> map) {
                    map.forEach((k, v) -> frontmatter.put(String.valueOf(k), v));
                }
            } catch (Exception ignored) {
                // Best-effort: a broken bundle should not crash the import.
            }
        }
        return new Parsed(normalizeConceptId(conceptId), frontmatter, body.strip());
    }

    /** Render frontmatter + body in the canonical OKF layout. */
    public static String render(Map<String, Object> frontmatter, String body) {
        StringBuilder sb = new StringBuilder("---\n");
        if (frontmatter != null) {
            for (Map.Entry<String, Object> entry : frontmatter.entrySet()) {
                if (entry.getKey() == null || entry.getKey().isBlank()) {
                    continue;
                }
                sb.append(entry.getKey()).append(": ")
                        .append(renderScalar(entry.getValue())).append('\n');
            }
        }
        sb.append("---\n\n").append(body == null ? "" : body.strip()).append('\n');
        return sb.toString();
    }

    /** Strip a leading frontmatter block, if present. */
    public static String stripFrontmatter(String content) {
        if (content == null) {
            return "";
        }
        Matcher matcher = FRONTMATTER.matcher(content.replace("\r\n", "\n"));
        return matcher.matches() ? matcher.group(2).strip() : content.strip();
    }

    /** {@code folder/name} → folder segments sanitised, {@code .md} removed. */
    public static String normalizeConceptId(String value) {
        if (value == null) {
            return "";
        }
        String text = value.strip().replace('\\', '/');
        while (text.startsWith("/")) {
            text = text.substring(1);
        }
        if (text.toLowerCase(Locale.ROOT).endsWith(".md")) {
            text = text.substring(0, text.length() - 3);
        }
        List<String> parts = new ArrayList<>();
        for (String part : text.split("/")) {
            String safe = safeSegment(part);
            if (!safe.isEmpty()) {
                parts.add(safe);
            }
        }
        return String.join("/", parts);
    }

    /** A URL/path-safe segment that preserves CJK characters. */
    public static String safeSegment(String value) {
        if (value == null) {
            return "";
        }
        String text = value.strip().toLowerCase(Locale.ROOT);
        if (text.endsWith(".md")) {
            text = text.substring(0, text.length() - 3);
        }
        text = SAFE_SEGMENT.matcher(text).replaceAll("-");
        text = text.replaceAll("^-+", "").replaceAll("-+$", "");
        return text.length() > 80 ? text.substring(0, 80) : text;
    }

    /** Last path segment of a concept id — the default page slug. */
    public static String slugOf(String conceptId) {
        if (conceptId == null || conceptId.isBlank()) {
            return "";
        }
        int slash = conceptId.lastIndexOf('/');
        return slash >= 0 ? conceptId.substring(slash + 1) : conceptId;
    }

    /** Markdown links under a {@code # Citations} heading. */
    public static List<String> citations(String body) {
        if (body == null || body.isBlank()) {
            return List.of();
        }
        Matcher heading = CITATIONS_HEADING.matcher(body);
        if (!heading.find()) {
            return List.of();
        }
        String section = body.substring(heading.end());
        List<String> targets = new ArrayList<>();
        Matcher link = MARKDOWN_LINK.matcher(section);
        while (link.find()) {
            String target = link.group(2).strip();
            if (!target.isEmpty()) {
                targets.add(target);
            }
        }
        return targets;
    }

    /** All Markdown link targets in a body, regardless of section. */
    public static List<String> links(String body) {
        List<String> targets = new ArrayList<>();
        if (body == null) {
            return targets;
        }
        Matcher matcher = MARKDOWN_LINK.matcher(body);
        while (matcher.find()) {
            String target = matcher.group(2).strip();
            if (!target.isEmpty()) {
                targets.add(target);
            }
        }
        return targets;
    }

    @SuppressWarnings("unchecked")
    public static List<String> toStringList(Object value) {
        if (value == null) {
            return List.of();
        }
        if (value instanceof List<?> list) {
            List<String> out = new ArrayList<>();
            for (Object item : list) {
                if (item != null) {
                    out.add(String.valueOf(item));
                }
            }
            return out;
        }
        if (value instanceof String text) {
            if (text.isBlank()) {
                return List.of();
            }
            return List.of(text);
        }
        return List.of(String.valueOf(value));
    }

    private static String renderScalar(Object value) {
        if (value == null) {
            return "\"\"";
        }
        if (value instanceof Number || value instanceof Boolean) {
            return String.valueOf(value);
        }
        if (value instanceof List<?> list) {
            StringBuilder sb = new StringBuilder("[");
            for (int i = 0; i < list.size(); i++) {
                if (i > 0) {
                    sb.append(", ");
                }
                sb.append(jsonString(String.valueOf(list.get(i))));
            }
            return sb.append(']').toString();
        }
        if (value instanceof Map<?, ?> map && !map.isEmpty()) {
            // Round-tripping nested maps as JSON keeps the frontmatter valid
            // YAML while remaining readable.
            return jsonString(new com.fasterxml.jackson.databind.ObjectMapper()
                    .valueToTree(map).toString());
        }
        return jsonString(String.valueOf(value));
    }

    private static String jsonString(String value) {
        StringBuilder sb = new StringBuilder("\"");
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> sb.append(c);
            }
        }
        return sb.append('"').toString();
    }
}