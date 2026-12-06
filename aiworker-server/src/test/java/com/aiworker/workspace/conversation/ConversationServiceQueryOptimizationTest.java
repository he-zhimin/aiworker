package com.aiworker.workspace.conversation;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import com.aiworker.agent.repository.AgentMapper;
import com.aiworker.workspace.conversation.model.ConversationEntity;
import com.aiworker.workspace.conversation.repository.ConversationMapper;
import com.aiworker.workspace.conversation.repository.MessageMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ConversationServiceQueryOptimizationTest {

    @Mock private ConversationMapper conversationMapper;
    @Mock private MessageMapper messageMapper;
    @Mock private AgentMapper agentMapper;
    @InjectMocks private ConversationService service;

    @BeforeAll
    static void initLambdaCache() {
        TableInfoHelper.initTableInfo(
                new MapperBuilderAssistant(new MybatisConfiguration(), ""),
                ConversationEntity.class);
    }

    @Test
    @DisplayName("new webchat conversation uses one lookup and persists creation-only fields")
    void newWebchatConversationUsesSingleLookup() {
        when(conversationMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(null);

        ConversationEntity result = service.getOrCreateWebchatConversation(
                "webchat:new", 7L, "webchat:visitor", 1L, "session-1", "  Visitor title  ");

        assertThat(result.getWebchatSessionId()).isEqualTo("session-1");
        assertThat(result.getTitle()).isEqualTo("Visitor title");
        verify(conversationMapper, times(1)).selectOne(any(LambdaQueryWrapper.class));
        verify(conversationMapper, times(1)).insert(any(ConversationEntity.class));
        verify(conversationMapper, times(1)).updateById(any(ConversationEntity.class));
    }

    @Test
    @DisplayName("existing webchat conversation uses one lookup and keeps stored session/title")
    void existingWebchatConversationUsesSingleLookupWithoutOverwrite() {
        ConversationEntity existing = conversation("webchat:existing");
        existing.setWebchatSessionId("stored-session");
        existing.setTitle("Stored title");
        when(conversationMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(existing);

        ConversationEntity result = service.getOrCreateWebchatConversation(
                "webchat:existing", 7L, "webchat:visitor", 1L, "new-session", "New title");

        assertThat(result.getWebchatSessionId()).isEqualTo("stored-session");
        assertThat(result.getTitle()).isEqualTo("Stored title");
        verify(conversationMapper, times(1)).selectOne(any(LambdaQueryWrapper.class));
        verify(conversationMapper, never()).insert(any(ConversationEntity.class));
        verify(conversationMapper, never()).updateById(any(ConversationEntity.class));
    }

    @Test
    @DisplayName("stream status update writes only the matching conversation without a lookup")
    void streamStatusUsesTargetedUpdate() {
        service.updateStreamStatus("conv-1", "running");

        ArgumentCaptor<LambdaUpdateWrapper<ConversationEntity>> captor =
                ArgumentCaptor.forClass(LambdaUpdateWrapper.class);
        verify(conversationMapper, times(1)).update(isNull(), captor.capture());
        verify(conversationMapper, never()).selectOne(any(LambdaQueryWrapper.class));
        assertThat(captor.getValue().getSqlSet()).contains("stream_status", "update_time");
        assertThat(captor.getValue().getTargetSql()).contains("conversation_id");
        assertThat(captor.getValue().getParamNameValuePairs().values())
                .contains("conv-1", "running");
    }

    private static ConversationEntity conversation(String id) {
        ConversationEntity entity = new ConversationEntity();
        entity.setConversationId(id);
        entity.setUsername("webchat:visitor");
        entity.setWorkspaceId(1L);
        return entity;
    }
}
