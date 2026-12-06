package com.aiworker.wiki.okf;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import com.aiworker.wiki.WikiProperties;
import com.aiworker.wiki.model.WikiPageEntity;
import com.aiworker.wiki.okf.dto.OkfSearchResult;
import com.aiworker.wiki.profile.WikiPageTypeProfileService;
import com.aiworker.wiki.service.WikiPageService;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class OkfConceptSearchServiceTest {

    private WikiPageService pageService;
    private OkfConceptSearchService searchService;

    @BeforeEach
    void setUp() {
        pageService = mock(WikiPageService.class);
        WikiPageTypeProfileService profileService = mock(WikiPageTypeProfileService.class);
        when(profileService.resolveOkfType(anyLong(), any())).thenReturn(null);
        OkfTypeMapper typeMapper = new OkfTypeMapper(profileService, new ObjectMapper());
        searchService = new OkfConceptSearchService(pageService, typeMapper,
                new WikiProperties(), new ObjectMapper());
    }

    @Test
    @DisplayName("ranks a title match above an unrelated page and adds 1-hop neighbours")
    void ranksMatches() {
        WikiPageEntity order = page(1L, "order-cancel", "订单取消流程", "concept",
                "[\"refund\"]");
        WikiPageEntity refund = page(2L, "refund", "退款规则", "concept", "[]");
        WikiPageEntity weather = page(3L, "weather", "天气预报", "concept", "[]");
        when(pageService.listByKbId(1L)).thenReturn(List.of(order, refund, weather));

        OkfSearchResult result = searchService.search(1L, "订单取消", 5);

        assertThat(result.concepts()).isNotEmpty();
        assertThat(result.concepts().get(0).slug()).isEqualTo("order-cancel");
        assertThat(result.related()).extracting(c -> c.slug()).contains("refund");
    }

    @Test
    @DisplayName("returns nothing for a blank query")
    void blankQuery() {
        when(pageService.listByKbId(1L)).thenReturn(List.of());
        assertThat(searchService.search(1L, "   ", 5).concepts()).isEmpty();
    }

    private WikiPageEntity page(Long id, String slug, String title, String pageType, String outgoing) {
        WikiPageEntity page = new WikiPageEntity();
        page.setId(id);
        page.setKbId(1L);
        page.setSlug(slug);
        page.setTitle(title);
        page.setSummary(title + " 摘要");
        page.setPageType(pageType);
        page.setOutgoingLinks(outgoing);
        page.setAliases("[]");
        return page;
    }
}