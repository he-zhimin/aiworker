package com.aiworker.sop.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import com.aiworker.llm.chatmodel.ProviderChatModelFactory;
import com.aiworker.llm.service.ModelConfigService;
import com.aiworker.sop.SopProperties;
import com.aiworker.sop.model.SopEntity;
import com.aiworker.workspace.conversation.ConversationService;
import com.aiworker.workspace.conversation.model.ConversationEntity;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class SopRouterServiceTest {

    private SopService sopService;
    private SopStateService stateService;
    private SopRouterService router;

    @BeforeEach
    void setUp() {
        sopService = mock(SopService.class);
        stateService = mock(SopStateService.class);
        ConversationService conversationService = mock(ConversationService.class);
        ModelConfigService modelConfigService = mock(ModelConfigService.class);
        ProviderChatModelFactory chatModelFactory = mock(ProviderChatModelFactory.class);

        SopProperties properties = new SopProperties();
        properties.getRouter().setLlmEnabled(false);
        properties.getRouter().setLexicalThreshold(1.0);

        ConversationEntity conversation = new ConversationEntity();
        conversation.setConversationId("conv-1");
        conversation.setWorkspaceId(1L);
        conversation.setAgentId(7L);
        when(conversationService.findByConversationId("conv-1")).thenReturn(conversation);

        router = new SopRouterService(sopService, stateService, properties, conversationService,
                modelConfigService, chatModelFactory, new ObjectMapper());
    }

    @Test
    @DisplayName("activates a matching published SOP via lexical score")
    void activatesLexicalMatch() {
        SopEntity sop = sop("订单取消", List.of("取消订单", "退单"));
        when(sopService.listPublishedForAgent(1L, 7L)).thenReturn(List.of(sop));
        when(sopService.parseTriggers(sop)).thenReturn(List.of("取消订单", "退单"));

        SopEntity activated = router.routeIfIdle("conv-1", 7L, "我要取消订单");

        assertThat(activated).isEqualTo(sop);
        verify(stateService).activate(eq("conv-1"), eq(1L), eq(sop), isNull());
    }

    @Test
    @DisplayName("does nothing when the conversation already has an active SOP")
    void skipsActiveConversation() {
        when(stateService.activeState("conv-1")).thenReturn(new com.aiworker.sop.model.ConversationSopStateEntity());

        assertThat(router.routeIfIdle("conv-1", 7L, "我要取消订单")).isNull();
    }

    @Test
    @DisplayName("does nothing when there are no published SOPs")
    void skipsNoCandidates() {
        when(sopService.listPublishedForAgent(any(), any())).thenReturn(List.of());

        assertThat(router.routeIfIdle("conv-1", 7L, "随便聊聊")).isNull();
    }

    private SopEntity sop(String name, List<String> triggers) {
        SopEntity sop = new SopEntity();
        sop.setId(1L);
        sop.setName(name);
        sop.setDescription("处理" + name);
        sop.setWorkspaceId(1L);
        sop.setTriggerIntentsJson("[\"取消订单\",\"退单\"]");
        return sop;
    }
}