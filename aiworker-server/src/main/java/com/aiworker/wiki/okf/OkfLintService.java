package com.aiworker.wiki.okf;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import com.aiworker.wiki.model.WikiPageEntity;
import com.aiworker.wiki.okf.dto.OkfLintIssue;
import com.aiworker.wiki.service.WikiPageService;
import com.aiworker.wiki.service.WikiScaffoldService;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Whole-KB OKF health check. Read-only: it reports issues and never mutates
 * pages. The existing {@code WikiLintJobService} remains the broken-link
 * rewrite job; this service covers the bundle-level invariants.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class OkfLintService {

    private final WikiPageService pageService;
    private final OkfTypeMapper typeMapper;
    private final ObjectMapper objectMapper;

    public List<OkfLintIssue> lint(Long kbId) {
        List<WikiPageEntity> pages = pageService.listByKbId(kbId).stream()
                .filter(page -> !WikiScaffoldService.SYSTEM_PAGE_TYPE.equals(page.getPageType()))
                .toList();

        Map<Long, OkfConceptType> types = new HashMap<>();
        Map<String, Integer> inbound = new HashMap<>();
        for (WikiPageEntity page : pages) {
            types.put(page.getId(), typeMapper.resolveOkfType(kbId, page));
            for (String target : parseArray(page.getOutgoingLinks())) {
                if (target != null && !target.isBlank()) {
                    inbound.merge(target.toLowerCase(Locale.ROOT), 1, Integer::sum);
                }
            }
        }

        List<OkfLintIssue> issues = new ArrayList<>();
        Map<String, List<WikiPageEntity>> byTitle = new LinkedHashMap<>();

        for (WikiPageEntity page : pages) {
            String slug = page.getSlug() == null ? "" : page.getSlug();
            String title = page.getTitle() == null ? slug : page.getTitle();
            OkfConceptType type = types.get(page.getId());

            if (page.getPageType() == null || page.getPageType().isBlank()) {
                issues.add(new OkfLintIssue("missing_type", conceptId(type, slug), slug, title,
                        "页面没有 pageType，无法稳定映射到 OKF 类型。"));
            }

            for (String broken : parseArray(page.getBrokenLinks())) {
                issues.add(new OkfLintIssue("broken_link", conceptId(type, slug), slug, title,
                        "链接目标不存在：" + broken));
            }

            boolean sourceType = type == OkfConceptType.SOURCE_DOCUMENT
                    || type == OkfConceptType.SOURCE_SECTION;
            if (!sourceType && inbound.getOrDefault(slug.toLowerCase(Locale.ROOT), 0) == 0) {
                issues.add(new OkfLintIssue("orphan_concept", conceptId(type, slug), slug, title,
                        "没有其它页面链接到该概念，渐进式发现时可能被跳过。"));
            }

            if (!sourceType && isBlank(page.getSourceRawIds())) {
                issues.add(new OkfLintIssue("missing_citation", conceptId(type, slug), slug, title,
                        "页面没有来源 raw material，无法回溯引用。"));
            }

            byTitle.computeIfAbsent(title.trim().toLowerCase(Locale.ROOT), key -> new ArrayList<>())
                    .add(page);
        }

        for (List<WikiPageEntity> group : byTitle.values()) {
            if (group.size() < 2) {
                continue;
            }
            for (WikiPageEntity page : group) {
                String slug = page.getSlug() == null ? "" : page.getSlug();
                issues.add(new OkfLintIssue("duplicate_title",
                        conceptId(types.get(page.getId()), slug), slug, page.getTitle(),
                        "存在重复标题：" + page.getTitle()));
            }
        }

        issues.sort(Comparator
                .comparing(OkfLintIssue::issueType)
                .thenComparing(OkfLintIssue::conceptId, Comparator.nullsLast(String::compareTo)));
        return issues;
    }

    private String conceptId(OkfConceptType type, String slug) {
        return type == null ? OkfMarkdown.safeSegment(slug) : typeMapper.conceptId(type, OkfMarkdown.safeSegment(slug));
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

    private static boolean isBlank(String value) {
        return value == null || value.isBlank() || "[]".equals(value.trim());
    }
}