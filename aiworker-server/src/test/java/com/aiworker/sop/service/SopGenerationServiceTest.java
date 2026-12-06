package com.aiworker.sop.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import com.aiworker.llm.chatmodel.ProviderChatModelFactory;
import com.aiworker.llm.service.ModelConfigService;
import com.aiworker.sop.SopProperties;
import com.aiworker.sop.dto.SopDraftResponse;
import com.aiworker.sop.dto.SopGenerateRequest;
import com.aiworker.tool.ToolRegistry;

import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class SopGenerationServiceTest {

    private SopGenerationService service;

    @BeforeEach
    void setUp() {
        ModelConfigService modelConfigService = mock(ModelConfigService.class);
        when(modelConfigService.getDefaultModel()).thenReturn(null);
        ToolRegistry toolRegistry = mock(ToolRegistry.class);
        when(toolRegistry.availableFunctionNames()).thenReturn(Set.of("wiki_search_pages", "web_search"));

        service = new SopGenerationService(
                new SopProperties(),
                modelConfigService,
                mock(ProviderChatModelFactory.class),
                new SopGraphValidator(),
                toolRegistry,
                new ObjectMapper());
    }

    @Test
    @DisplayName("falls back to a valid three-node draft when no model is configured")
    void fallsBackWithoutModel() {
        SopDraftResponse draft = service.generate(
                new SopGenerateRequest("客户回访", "对已成交客户做电话回访并记录结果", null));

        assertThat(draft.fallback()).isTrue();
        assertThat(draft.validation().valid()).isTrue();
        assertThat(draft.graph().getNodes()).hasSize(3);
        assertThat(draft.triggerIntents()).contains("客户回访");
        assertThat(draft.warnings()).isNotEmpty();
    }

    @Test
    @DisplayName("parses a model-produced graph and trigger intents")
    void parsesModelDraft() throws Exception {
        String json = """
                {
                  "name":"投诉处理",
                  "description":"处理客户投诉",
                  "trigger_intents":["投诉","客诉"],
                  "graph":{
                    "startNodeId":"collect",
                    "terminalNodeIds":["done"],
                    "nodes":[
                      {"nodeId":"collect","type":"collect_info","name":"收集投诉","instruction":"收集投诉内容"},
                      {"nodeId":"done","type":"terminal","name":"完成","instruction":"反馈结果"}
                    ],
                    "edges":[{"from":"collect","to":"done","condition":"信息齐全"}]
                  },
                  "warnings":["请补充知识范围"]
                }
                """;

        SopDraftResponse draft = service.parseDraft(json, "fallback", "fallback desc");

        assertThat(draft.fallback()).isFalse();
        assertThat(draft.name()).isEqualTo("投诉处理");
        assertThat(draft.triggerIntents()).containsExactly("投诉", "客诉");
        assertThat(draft.validation().valid()).isTrue();
        assertThat(draft.warnings()).contains("请补充知识范围");
    }

    @Test
    @DisplayName("flags an invalid graph instead of pretending it is publishable")
    void flagsInvalidGraph() throws Exception {
        String json = """
                {"name":"坏流程","graph":{"startNodeId":"missing","terminalNodeIds":["done"],"nodes":[],"edges":[]}}
                """;

        SopDraftResponse draft = service.parseDraft(json, "fallback", "desc");

        assertThat(draft.validation().valid()).isFalse();
        assertThat(draft.validation().errors()).isNotEmpty();
        assertThat(draft.warnings()).anyMatch(w -> w.contains("未通过结构校验"));
    }
}