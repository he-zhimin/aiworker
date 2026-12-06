package com.aiworker.wiki.discovery.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import com.aiworker.llm.chatmodel.ProviderChatModelFactory;
import com.aiworker.llm.service.ModelConfigService;
import com.aiworker.sop.dto.SopValidationResult;
import com.aiworker.sop.model.SopEntity;
import com.aiworker.sop.service.SopService;
import com.aiworker.tool.model.ToolEntity;
import com.aiworker.tool.repository.ToolMapper;
import com.aiworker.wiki.WikiProperties;
import com.aiworker.wiki.discovery.model.WikiDiscoverySuggestionEntity;
import com.aiworker.wiki.discovery.repository.WikiDiscoverySuggestionMapper;
import com.aiworker.wiki.model.WikiKnowledgeBaseEntity;
import com.aiworker.wiki.model.WikiRawMaterialEntity;
import com.aiworker.wiki.service.WikiKnowledgeBaseService;
import com.aiworker.wiki.service.WikiRawMaterialService;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class WikiDiscoveryServiceTest {

    private WikiDiscoverySuggestionMapper suggestionMapper;
    private SopService sopService;
    private ToolMapper toolMapper;
    private WikiDiscoveryService service;

    @BeforeEach
    void setUp() {
        suggestionMapper = mock(WikiDiscoverySuggestionMapper.class);
        sopService = mock(SopService.class);
        toolMapper = mock(ToolMapper.class);
        when(sopService.validate(any())).thenReturn(SopValidationResult.ok(List.of()));

        service = new WikiDiscoveryService(
                suggestionMapper,
                mock(WikiRawMaterialService.class),
                mock(WikiKnowledgeBaseService.class),
                new WikiProperties(),
                mock(ModelConfigService.class),
                mock(ProviderChatModelFactory.class),
                sopService,
                toolMapper,
                new ObjectMapper());
    }

    @Test
    @DisplayName("persists valid SOP/tool/warning suggestions and drops unsafe ones")
    void persistsValidDiscoveries() {
        String json = """
                {"discoveries":[
                  {"type":"sop","title":"订单取消流程","reason":"原文有步骤",
                   "payload":{"name":"订单取消","graph":{"startNodeId":"a","terminalNodeIds":["b"],
                     "nodes":[{"nodeId":"a","name":"收集"},{"nodeId":"b","name":"完成"}],
                     "edges":[{"from":"a","to":"b"}]}}},
                  {"type":"tool","title":"订单查询","reason":"原文有接口",
                   "payload":{"name":"order.lookup","url":"http://example.com/order","method":"GET"}},
                  {"type":"tool","title":"无接口工具","payload":{"name":"no.url"}},
                  {"type":"warning","title":"缺少接口细节","payload":{}},
                  {"type":"other","title":"忽略","payload":{}}
                ]}
                """;

        int created = service.persistDiscoveries(kb(), raw(), json);

        assertThat(created).isEqualTo(3);
        verify(suggestionMapper, org.mockito.Mockito.times(3)).insert(any(WikiDiscoverySuggestionEntity.class));
    }

    @Test
    @DisplayName("confirming a tool suggestion creates a disabled tool draft")
    void confirmsTool() {
        WikiDiscoverySuggestionEntity entity = suggestion("tool",
                "{\"name\":\"order.lookup\",\"display_name\":\"订单查询\",\"description\":\"查订单\",\"url\":\"http://x\"}");
        when(suggestionMapper.selectById(1L)).thenReturn(entity);
        when(toolMapper.selectOne(any())).thenReturn(null);

        Map<String, Object> result = service.confirm(1L, 1L);

        assertThat(result.get("status")).isEqualTo("confirmed");
        org.mockito.ArgumentCaptor<ToolEntity> captor =
                org.mockito.ArgumentCaptor.forClass(ToolEntity.class);
        verify(toolMapper).insert(captor.capture());
        assertThat(captor.getValue().getEnabled()).isFalse();
        assertThat(captor.getValue().getName()).isEqualTo("order.lookup");
        assertThat(entity.getStatus()).isEqualTo("confirmed");
    }

    @Test
    @DisplayName("confirming an SOP suggestion creates a draft")
    void confirmsSop() {
        WikiDiscoverySuggestionEntity entity = suggestion("sop",
                "{\"name\":\"订单取消\",\"description\":\"取消订单\",\"trigger_intents\":[\"取消订单\"],"
                        + "\"graph\":{\"startNodeId\":\"a\",\"terminalNodeIds\":[\"b\"],"
                        + "\"nodes\":[{\"nodeId\":\"a\",\"name\":\"收集\"},{\"nodeId\":\"b\",\"name\":\"完成\"}],"
                        + "\"edges\":[{\"from\":\"a\",\"to\":\"b\"}]}}");
        when(suggestionMapper.selectById(1L)).thenReturn(entity);
        SopEntity sop = new SopEntity();
        sop.setId(9L);
        when(sopService.createDraft(eq(1L), isNull(), eq("订单取消"), anyString(), any(), any(), isNull()))
                .thenReturn(sop);

        Map<String, Object> result = service.confirm(1L, 1L);

        assertThat(result.get("sopId")).isEqualTo("9");
        assertThat(result.get("kind")).isEqualTo("sop");
    }

    @Test
    @DisplayName("rejecting a pending suggestion flips its status")
    void rejects() {
        WikiDiscoverySuggestionEntity entity = suggestion("warning", "{}");
        when(suggestionMapper.selectById(1L)).thenReturn(entity);

        service.reject(1L, 1L);

        assertThat(entity.getStatus()).isEqualTo("rejected");
    }

    private WikiDiscoverySuggestionEntity suggestion(String type, String payload) {
        WikiDiscoverySuggestionEntity entity = new WikiDiscoverySuggestionEntity();
        entity.setId(1L);
        entity.setWorkspaceId(1L);
        entity.setKbId(1L);
        entity.setRawId(2L);
        entity.setSuggestionType(type);
        entity.setTitle("测试建议");
        entity.setStatus("pending");
        entity.setPayloadJson(payload);
        return entity;
    }

    private WikiKnowledgeBaseEntity kb() {
        WikiKnowledgeBaseEntity kb = new WikiKnowledgeBaseEntity();
        kb.setId(1L);
        kb.setWorkspaceId(1L);
        return kb;
    }

    private WikiRawMaterialEntity raw() {
        WikiRawMaterialEntity raw = new WikiRawMaterialEntity();
        raw.setId(2L);
        raw.setKbId(1L);
        return raw;
    }
}