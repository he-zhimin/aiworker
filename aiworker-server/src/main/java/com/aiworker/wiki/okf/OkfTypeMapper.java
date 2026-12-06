package com.aiworker.wiki.okf;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import com.aiworker.wiki.model.WikiPageEntity;
import com.aiworker.wiki.profile.WikiPageTypeProfileService;

import java.util.Locale;
import java.util.Map;

/**
 * Maps between AIWorker wiki page types and OKF concept types.
 *
 * <p>Resolution order for export:
 * <ol>
 *   <li>{@code metadata_json.okf_type} — explicit per-page override</li>
 *   <li>the KB pageType profile's {@code okfType}</li>
 *   <li>a built-in pageType default</li>
 * </ol>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class OkfTypeMapper {

    private final WikiPageTypeProfileService profileService;
    private final ObjectMapper objectMapper;

    /** The OKF type a page should be exported as. Never null. */
    public OkfConceptType resolveOkfType(Long kbId, WikiPageEntity page) {
        if (page == null) {
            return OkfConceptType.TOPIC;
        }
        OkfConceptType override = readMetadataOverride(page.getMetadataJson());
        if (override != null) {
            return override;
        }
        String configured = profileService.resolveOkfType(kbId, page.getPageType());
        OkfConceptType fromProfile = OkfConceptType.fromWire(configured);
        if (fromProfile != null) {
            return fromProfile;
        }
        return defaultForPageType(page.getPageType());
    }

    /** Built-in pageType → OKF type default. */
    public OkfConceptType defaultForPageType(String pageType) {
        String type = pageType == null ? "" : pageType.trim().toLowerCase(Locale.ROOT);
        return switch (type) {
            case "source" -> OkfConceptType.SOURCE_DOCUMENT;
            case "synthesis", "process", "playbook", "rule" -> OkfConceptType.PLAYBOOK;
            case "business_rule" -> OkfConceptType.BUSINESS_RULE;
            case "query_analysis" -> OkfConceptType.QUERY_ANALYSIS;
            default -> OkfConceptType.TOPIC;
        };
    }

    /**
     * The wiki pageType used when importing a concept.
     * Source types keep the {@code source} provenance marker; playbooks and
     * business rules map onto the existing {@code process} type; everything
     * else becomes a {@code concept} page. The original OKF type is preserved
     * in page metadata for a lossless round-trip.
     */
    public String toPageType(OkfConceptType type) {
        if (type == null) {
            return "concept";
        }
        return switch (type) {
            case SOURCE_DOCUMENT, SOURCE_SECTION -> "source";
            case PLAYBOOK, BUSINESS_RULE -> "process";
            case TOPIC, QUERY_ANALYSIS -> "concept";
        };
    }

    /** Bundle-relative folder for a concept. */
    public String folder(OkfConceptType type) {
        return type == null ? "topics" : type.folder();
    }

    /** Stable concept id: {@code folder/slug}. */
    public String conceptId(OkfConceptType type, String slug) {
        return folder(type) + "/" + slug;
    }

    /** Metadata block written on import; also what {@link #readMetadataOverride} reads. */
    public String buildImportMetadata(OkfConceptType type, String conceptId,
                                      Map<String, Object> frontmatter) {
        try {
            Map<String, Object> metadata = new java.util.LinkedHashMap<>();
            metadata.put("okf_type", type.wireName());
            metadata.put("okf_concept_id", conceptId);
            metadata.put("okf_import", true);
            if (frontmatter != null && !frontmatter.isEmpty()) {
                metadata.put("okf_frontmatter", frontmatter);
            }
            return objectMapper.writeValueAsString(metadata);
        } catch (Exception e) {
            log.warn("[OKF] Failed to serialize import metadata for {}: {}", conceptId, e.getMessage());
            return null;
        }
    }

    private OkfConceptType readMetadataOverride(String metadataJson) {
        if (metadataJson == null || metadataJson.isBlank()) {
            return null;
        }
        try {
            JsonNode root = objectMapper.readTree(metadataJson);
            JsonNode value = root.get("okf_type");
            if (value != null && value.isTextual()) {
                return OkfConceptType.fromWire(value.asText());
            }
        } catch (Exception e) {
            log.debug("[OKF] Ignoring malformed page metadata: {}", e.getMessage());
        }
        return null;
    }
}