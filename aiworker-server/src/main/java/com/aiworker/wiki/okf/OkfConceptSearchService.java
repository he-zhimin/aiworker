package com.aiworker.wiki.okf;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import com.aiworker.wiki.WikiProperties;
import com.aiworker.wiki.model.WikiPageEntity;
import com.aiworker.wiki.okf.dto.OkfConceptCard;
import com.aiworker.wiki.okf.dto.OkfSearchResult;
import com.aiworker.wiki.service.WikiPageService;
import com.aiworker.wiki.service.WikiScaffoldService;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Concept-first retrieval: score wiki concept cards lexically before paying
 * for chunk retrieval. Mirrors the "先找页面、再看原文" flow of OKF bundles
 * while staying entirely on top of the existing wiki tables.
 */
@Component
@RequiredArgsConstructor
public class OkfConceptSearchService {

    private static final double MIN_SCORE = 4.0;
    private static final Pattern TOKEN = Pattern.compile("[A-Za-z0-9_.:/-]{2,}|[\\u4e00-\\u9fff]{2,}");

    private final WikiPageService pageService;
    private final OkfTypeMapper typeMapper;
    private final WikiProperties properties;
    private final ObjectMapper objectMapper;

    /** Full result: direct hits plus their 1-hop neighbours. */
    public OkfSearchResult search(Long kbId, String query, int limit) {
        List<WikiPageEntity> pages = loadPages(kbId);
        Map<String, WikiPageEntity> bySlug = indexBySlug(pages);
        List<WikiPageEntity> hits = score(query, pages, limit);
        List<OkfConceptCard> concepts = new ArrayList<>();
        for (WikiPageEntity page : hits) {
            concepts.add(card(kbId, page, 0.0));
        }
        List<OkfConceptCard> related = new ArrayList<>();
        Map<String, WikiPageEntity> seen = new LinkedHashMap<>();
        for (WikiPageEntity hit : hits) {
            for (String target : parseArray(hit.getOutgoingLinks())) {
                WikiPageEntity neighbor = bySlug.get(target.toLowerCase(Locale.ROOT));
                if (neighbor == null || hits.contains(neighbor)) {
                    continue;
                }
                if (seen.putIfAbsent(neighbor.getSlug(), neighbor) == null) {
                    related.add(card(kbId, neighbor, 0.0));
                    if (related.size() >= 6) {
                        break;
                    }
                }
            }
            if (related.size() >= 6) {
                break;
            }
        }
        return new OkfSearchResult(query, concepts, related);
    }

    /** Page rows for callers that want to expand a concept hit into content. */
    public List<WikiPageEntity> searchPages(Long kbId, String query, int limit) {
        return score(query, loadPages(kbId), limit);
    }

    /** Build a concept card without a query score. */
    public OkfConceptCard card(Long kbId, WikiPageEntity page) {
        return card(kbId, page, 0.0);
    }

    private List<WikiPageEntity> loadPages(Long kbId) {
        int max = properties.getOkf() != null
                ? properties.getOkf().getMaxConceptCandidates() : 4000;
        List<WikiPageEntity> pages = pageService.listByKbId(kbId).stream()
                .filter(page -> page.getSlug() != null && !page.getSlug().isBlank())
                .filter(page -> !WikiScaffoldService.SYSTEM_PAGE_TYPE.equals(page.getPageType()))
                .toList();
        return (max > 0 && pages.size() > max) ? pages.subList(0, max) : pages;
    }

    private List<WikiPageEntity> score(String query, List<WikiPageEntity> pages, int limit) {
        if (query == null || query.isBlank() || pages.isEmpty()) {
            return List.of();
        }
        List<String> tokens = tokens(query);
        List<Scored> scored = new ArrayList<>();
        String lowerQuery = query.toLowerCase(Locale.ROOT);
        for (WikiPageEntity page : pages) {
            OkfConceptType type = typeMapper.resolveOkfType(page.getKbId(), page);
            String heading = buildHeading(page, type);
            double score = 0.0;
            boolean matched = false;
            for (String token : tokens) {
                if (token.isBlank()) {
                    continue;
                }
                if (heading.contains(token)) {
                    score += 6.0 + Math.min(token.length(), 6);
                    matched = true;
                }
            }
            if (heading.contains(lowerQuery)) {
                score += 10;
                matched = true;
            }
            if (type == OkfConceptType.SOURCE_DOCUMENT || type == OkfConceptType.SOURCE_SECTION) {
                score -= 2;
            }
            if (matched && score >= MIN_SCORE) {
                scored.add(new Scored(page, score));
            }
        }
        int effectiveLimit = limit > 0 ? limit : 8;
        return scored.stream()
                .sorted(Comparator.comparingDouble(Scored::score).reversed()
                        .thenComparing(s -> s.page().getTitle(),
                                Comparator.nullsLast(String::compareToIgnoreCase)))
                .limit(effectiveLimit)
                .map(Scored::page)
                .toList();
    }

    private String buildHeading(WikiPageEntity page, OkfConceptType type) {
        List<String> parts = new ArrayList<>();
        parts.add(page.getSlug());
        parts.add(page.getTitle());
        parts.add(page.getSummary());
        parts.add(page.getPageType());
        if (type != null) {
            parts.add(type.wireName());
            parts.add(type.folder());
        }
        parts.addAll(parseArray(page.getAliases()));
        return String.join(" ", parts.stream().filter(s -> s != null && !s.isBlank()).toList())
                .toLowerCase(Locale.ROOT);
    }

    private OkfConceptCard card(Long kbId, WikiPageEntity page, double score) {
        OkfConceptType type = typeMapper.resolveOkfType(kbId, page);
        String slug = page.getSlug() == null ? "" : page.getSlug();
        String conceptId = typeMapper.conceptId(type, OkfMarkdown.safeSegment(slug));
        return new OkfConceptCard(
                page.getId() == null ? null : String.valueOf(page.getId()),
                conceptId,
                slug,
                page.getTitle(),
                type.wireName(),
                page.getPageType(),
                type.folder(),
                page.getSummary(),
                parseArray(page.getOutgoingLinks()),
                parseArray(page.getAliases()),
                List.of(),
                score);
    }

    private Map<String, WikiPageEntity> indexBySlug(List<WikiPageEntity> pages) {
        Map<String, WikiPageEntity> index = new LinkedHashMap<>();
        for (WikiPageEntity page : pages) {
            if (page.getSlug() != null) {
                index.putIfAbsent(page.getSlug().toLowerCase(Locale.ROOT), page);
            }
        }
        return index;
    }

    private List<String> tokens(String query) {
        List<String> tokens = new ArrayList<>();
        Set<String> seen = new java.util.LinkedHashSet<>();
        Matcher matcher = TOKEN.matcher(query);
        while (matcher.find()) {
            String token = matcher.group().toLowerCase(Locale.ROOT);
            if (token.length() < 2) {
                continue;
            }
            if (seen.add(token)) {
                tokens.add(token);
            }
            if (token.matches("[\\u4e00-\\u9fff]{3,}")) {
                for (int size = 4; size >= 2; size--) {
                    if (token.length() <= size) {
                        continue;
                    }
                    for (int i = 0; i + size <= token.length(); i++) {
                        String gram = token.substring(i, i + size);
                        if (seen.add(gram)) {
                            tokens.add(gram);
                        }
                    }
                }
            }
            if (tokens.size() >= 96) {
                break;
            }
        }
        return tokens;
    }

    private List<String> parseArray(String json) {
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

    private record Scored(WikiPageEntity page, double score) {
    }
}