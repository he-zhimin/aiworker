package com.aiworker.workspace.core.service;

import org.junit.jupiter.api.Test;
import com.aiworker.exception.aiworkerException;
import com.aiworker.wiki.model.WikiKnowledgeBaseEntity;
import com.aiworker.wiki.service.WikiKnowledgeBaseService;
import com.aiworker.workspace.conversation.repository.ConversationMapper;
import com.aiworker.workspace.core.model.WorkspaceEntity;
import com.aiworker.workspace.core.repository.WorkspaceMapper;
import com.aiworker.workspace.core.repository.WorkspaceMemberMapper;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class WorkspaceServiceDeleteTest {

    private final WorkspaceMapper workspaceMapper = mock(WorkspaceMapper.class);
    private final WorkspaceMemberMapper memberMapper = mock(WorkspaceMemberMapper.class);
    private final ConversationMapper conversationMapper = mock(ConversationMapper.class);
    private final WikiKnowledgeBaseService wikiKnowledgeBaseService = mock(WikiKnowledgeBaseService.class);
    private final WorkspaceService service = new WorkspaceService(
            workspaceMapper, memberMapper, conversationMapper, wikiKnowledgeBaseService, null);

    private WorkspaceEntity workspace(String slug) {
        WorkspaceEntity ws = new WorkspaceEntity();
        ws.setId(1L);
        ws.setName("SRM");
        ws.setSlug(slug);
        return ws;
    }

    private WikiKnowledgeBaseEntity kb(long id) {
        WikiKnowledgeBaseEntity kb = new WikiKnowledgeBaseEntity();
        kb.setId(id);
        kb.setWorkspaceId(1L);
        return kb;
    }

    @Test
    void deleteCascadesKnowledgeBasesAndMembers() {
        when(workspaceMapper.selectById(1L)).thenReturn(workspace("srm"));
        when(wikiKnowledgeBaseService.listByWorkspace(1L)).thenReturn(List.of(kb(10L), kb(11L)));

        service.delete(1L);

        verify(wikiKnowledgeBaseService).delete(10L);
        verify(wikiKnowledgeBaseService).delete(11L);
        verify(memberMapper).delete(any());
        verify(workspaceMapper).deleteById(1L);
    }

    @Test
    void deleteWorksWithoutKnowledgeBases() {
        when(workspaceMapper.selectById(1L)).thenReturn(workspace("srm"));
        when(wikiKnowledgeBaseService.listByWorkspace(1L)).thenReturn(List.of());

        service.delete(1L);

        verify(wikiKnowledgeBaseService, never()).delete(anyLong());
        verify(memberMapper).delete(any());
        verify(workspaceMapper).deleteById(1L);
    }

    @Test
    void deleteRejectsDefaultWorkspace() {
        when(workspaceMapper.selectById(1L)).thenReturn(workspace("default"));

        aiworkerException ex = assertThrows(aiworkerException.class, () -> service.delete(1L));

        assertEquals("err.workspace.cannot_delete_default", ex.getMsgKey());
        verify(workspaceMapper, never()).deleteById(anyLong());
    }
}