package com.aiworker.wiki.okf;

import java.util.Locale;

/**
 * The six OKF concept types recognised by the bundle format.
 *
 * <p>Wire names are the values written into concept frontmatter
 * ({@code type: Playbook}). The folder is the bundle-relative directory a
 * concept of that type is exported under.
 */
public enum OkfConceptType {

    SOURCE_DOCUMENT("Source Document", "sources"),
    SOURCE_SECTION("Source Section", "sources"),
    TOPIC("Topic", "topics"),
    PLAYBOOK("Playbook", "playbooks"),
    BUSINESS_RULE("Business Rule", "rules"),
    QUERY_ANALYSIS("Query Analysis", "query-analysis");

    private final String wireName;
    private final String folder;

    OkfConceptType(String wireName, String folder) {
        this.wireName = wireName;
        this.folder = folder;
    }

    public String wireName() {
        return wireName;
    }

    public String folder() {
        return folder;
    }

    /**
     * Case-insensitive lookup accepting either the wire name or the enum name.
     * Returns {@code null} for unknown values so callers can decide whether to
     * fall back or surface a lint issue.
     */
    public static OkfConceptType fromWire(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String normalized = value.trim().toLowerCase(Locale.ROOT);
        for (OkfConceptType type : values()) {
            if (type.wireName.toLowerCase(Locale.ROOT).equals(normalized)
                    || type.name().toLowerCase(Locale.ROOT).equals(normalized)) {
                return type;
            }
        }
        return null;
    }
}