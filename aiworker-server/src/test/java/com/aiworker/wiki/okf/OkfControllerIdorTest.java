package com.aiworker.wiki.okf;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import com.aiworker.auth.service.AgentScopeGuard;
import com.aiworker.exception.aiworkerException;
import com.aiworker.wiki.model.WikiKnowledgeBaseEntity;
import com.aiworker.wiki.service.WikiKnowledgeBaseService;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class OkfControllerIdorTest {

    private WikiKnowledgeBaseService kbService;
    private OkfController controller;

    @BeforeEach
    void setUp() {
        kbService = mock(WikiKnowledgeBaseService.class);
        controller = new OkfController(
                kbService,
                mock(AgentScopeGuard.class),
                mock(OkfBundleExporter.class),
                mock(OkfBundleImporter.class),
                mock(OkfLintService.class),
                mock(OkfConceptSearchService.class));
    }

    @Test
    @DisplayName("lint on another workspace's KB -> 403")
    void crossWorkspaceRejected() {
        WikiKnowledgeBaseEntity kb = new WikiKnowledgeBaseEntity();
        kb.setId(10L);
        kb.setWorkspaceId(2L);
        when(kbService.getById(10L)).thenReturn(kb);

        assertThatThrownBy(() -> controller.lint(10L, 1L))
                .isInstanceOf(aiworkerException.class)
                .satisfies(e -> assertThat(((aiworkerException) e).getCode()).isEqualTo(403));
    }

    @Test
    @DisplayName("unknown KB -> 404")
    void missingKbRejected() {
        when(kbService.getById(99L)).thenReturn(null);

        assertThatThrownBy(() -> controller.lint(99L, 1L))
                .isInstanceOf(aiworkerException.class)
                .satisfies(e -> assertThat(((aiworkerException) e).getCode()).isEqualTo(404));
    }
}