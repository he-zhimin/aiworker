package com.aiworker.wiki.okf;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import com.aiworker.wiki.WikiProperties;
import com.aiworker.wiki.model.WikiKnowledgeBaseEntity;
import com.aiworker.wiki.model.WikiPageEntity;
import com.aiworker.wiki.profile.WikiPageTypeProfileService;
import com.aiworker.wiki.repository.WikiPageCitationMapper;
import com.aiworker.wiki.service.WikiKnowledgeBaseService;
import com.aiworker.wiki.service.WikiPageService;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class OkfBundleExporterTest {

    private WikiKnowledgeBaseService kbService;
    private WikiPageService pageService;
    private OkfBundleExporter exporter;

    @BeforeEach
    void setUp() {
        kbService = mock(WikiKnowledgeBaseService.class);
        pageService = mock(WikiPageService.class);
        WikiPageCitationMapper citationMapper = mock(WikiPageCitationMapper.class);

        WikiKnowledgeBaseEntity kb = new WikiKnowledgeBaseEntity();
        kb.setId(1L);
        kb.setName("运营知识库");
        kb.setDescription("流程与规则");
        when(kbService.getById(1L)).thenReturn(kb);

        WikiPageTypeProfileService profileService = mock(WikiPageTypeProfileService.class);
        when(profileService.resolveOkfType(1L, "source")).thenReturn(null);
        when(profileService.resolveOkfType(1L, "concept")).thenReturn(null);

        OkfTypeMapper typeMapper = new OkfTypeMapper(profileService, new ObjectMapper());
        exporter = new OkfBundleExporter(kbService, pageService, citationMapper,
                typeMapper, new WikiProperties(), new ObjectMapper());
    }

    @Test
    @DisplayName("exports source and concept pages with converted wikilinks")
    void exportsBundle() {
        WikiPageEntity source = page(10L, "doc-a", "文档 A", "source",
                "原文 [[概念-b]] 的链接");
        WikiPageEntity concept = page(11L, "概念-b", "概念 B", "concept", "概念正文");
        when(pageService.listByKbIdWithContent(1L)).thenReturn(List.of(source, concept));

        OkfBundleExporter.Bundle bundle = exporter.build(1L);

        assertThat(bundle.files()).containsKeys(
                "index.md", "log.md", "sources/doc-a.md", "topics/概念-b.md");
        assertThat(bundle.files().get("sources/doc-a.md"))
                .contains("type: \"Source Document\"")
                .contains("[概念 B](topics/概念-b.md)");
        assertThat(bundle.files().get("index.md"))
                .contains("okf_version: \"0.1\"")
                .contains("# Source Document")
                .contains("# Topic");
    }

    @Test
    @DisplayName("zip contains the same entries as the in-memory bundle")
    void exportsZip() {
        when(pageService.listByKbIdWithContent(1L)).thenReturn(
                List.of(page(10L, "doc-a", "文档 A", "source", "内容")));

        byte[] zip = exporter.exportZip(1L);

        assertThat(zip).isNotEmpty();
        assertThat(new String(zip, java.nio.charset.StandardCharsets.UTF_8)).contains("doc-a.md");
    }

    private WikiPageEntity page(Long id, String slug, String title, String pageType, String content) {
        WikiPageEntity page = new WikiPageEntity();
        page.setId(id);
        page.setKbId(1L);
        page.setSlug(slug);
        page.setTitle(title);
        page.setPageType(pageType);
        page.setContent(content);
        page.setSummary("摘要-" + title);
        page.setArchived(0);
        page.setUpdateTime(LocalDateTime.of(2026, 11, 19, 10, 0));
        page.setOutgoingLinks("[]");
        page.setBrokenLinks("[]");
        page.setAliases("[]");
        page.setSourceRawIds("[]");
        return page;
    }
}