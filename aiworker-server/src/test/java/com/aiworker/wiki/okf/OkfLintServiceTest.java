package com.aiworker.wiki.okf;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import com.aiworker.wiki.model.WikiPageEntity;
import com.aiworker.wiki.okf.dto.OkfLintIssue;
import com.aiworker.wiki.profile.WikiPageTypeProfileService;
import com.aiworker.wiki.service.WikiPageService;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class OkfLintServiceTest {

    private WikiPageService pageService;
    private OkfLintService lintService;

    @BeforeEach
    void setUp() {
        pageService = mock(WikiPageService.class);
        WikiPageTypeProfileService profileService = mock(WikiPageTypeProfileService.class);
        when(profileService.resolveOkfType(anyLong(), any())).thenReturn(null);
        OkfTypeMapper typeMapper = new OkfTypeMapper(profileService, new ObjectMapper());
        lintService = new OkfLintService(pageService, typeMapper, new ObjectMapper());
    }

    @Test
    @DisplayName("reports broken links, orphans, duplicate titles and missing sources")
    void reportsIssues() {
        WikiPageEntity a = page(1L, "a", "重复标题", "concept", "[]",
                "[\"missing-page\"]", "[]");
        WikiPageEntity b = page(2L, "b", "重复标题", "concept", "[]", "[]", "[]");
        when(pageService.listByKbId(1L)).thenReturn(List.of(a, b));

        List<OkfLintIssue> issues = lintService.lint(1L);

        assertThat(issues).extracting(OkfLintIssue::issueType)
                .contains("broken_link", "orphan_concept", "duplicate_title", "missing_citation");
    }

    @Test
    @DisplayName("a linked page with a source is clean")
    void cleanPage() {
        WikiPageEntity source = page(1L, "doc", "来源文档", "source", "[]", "[]", "[]");
        WikiPageEntity concept = page(2L, "a", "概念 A", "concept", "[\"a\"]", "[]", "[1]");
        when(pageService.listByKbId(1L)).thenReturn(List.of(source, concept));

        // Self-link counts as inbound for this simple checker; a source page is
        // exempt from orphan/citation checks.
        List<OkfLintIssue> issues = lintService.lint(1L);

        assertThat(issues).isEmpty();
    }

    private WikiPageEntity page(Long id, String slug, String title, String pageType,
                                String outgoing, String broken, String sources) {
        WikiPageEntity page = new WikiPageEntity();
        page.setId(id);
        page.setKbId(1L);
        page.setSlug(slug);
        page.setTitle(title);
        page.setPageType(pageType);
        page.setOutgoingLinks(outgoing);
        page.setBrokenLinks(broken);
        page.setSourceRawIds(sources);
        page.setAliases("[]");
        return page;
    }
}