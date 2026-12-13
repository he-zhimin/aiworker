package com.aiworker.codeproject.service;

import com.aiworker.agent.AgentService;
import com.aiworker.codeproject.model.CodeProjectEntity;
import com.aiworker.codeproject.repository.CodeProjectMapper;
import com.aiworker.domain.repository.BusinessDomainMapper;
import com.aiworker.exception.aiworkerException;
import com.aiworker.security.credentials.CredentialCipher;
import com.baomidou.mybatisplus.core.conditions.Wrapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class CodeProjectCredentialTest {

    private static final String KEY = "0123456789abcdef0123456789abcdef";
    private static final String TOKEN = "glpat-abcdefghijklmnop";

    private final CodeProjectMapper mapper = mock(CodeProjectMapper.class);
    private final AgentService agentService = mock(AgentService.class);
    private final BusinessDomainMapper domains = mock(BusinessDomainMapper.class);
    private final CredentialCipher cipher = new CredentialCipher("", KEY);
    private CodeProjectService service;

    @BeforeEach
    void setUp() {
        service = new CodeProjectService(mapper, agentService, domains, cipher);
    }

    private CodeProjectEntity project() {
        CodeProjectEntity project = new CodeProjectEntity();
        project.setBusinessDomainId(1L);
        project.setName("repo");
        project.setSlug("repo");
        project.setIsDefault(false);
        return project;
    }

    @Test
    void createStoresCipherNotPlaintext() {
        when(mapper.selectOne(any(Wrapper.class))).thenReturn(null);
        CodeProjectEntity input = project();
        input.setGitUsername("bot");
        CodeProjectEntity created = service.create(input, TOKEN);

        ArgumentCaptor<CodeProjectEntity> captor = ArgumentCaptor.forClass(CodeProjectEntity.class);
        verify(mapper).insert(captor.capture());
        assertNotEquals(TOKEN, captor.getValue().getGitTokenCipher());
        assertEquals(TOKEN, cipher.decrypt(captor.getValue().getGitTokenCipher()));
        assertEquals("bot", created.getGitUsername());
    }

    @Test
    void updateWithNullTokenKeepsExistingCipher() {
        CodeProjectEntity existing = project();
        existing.setId(7L);
        existing.setGitTokenCipher(cipher.encrypt(TOKEN));
        when(mapper.selectById(7L)).thenReturn(existing);

        service.update(7L, new CodeProjectEntity());

        verify(mapper).updateById(argThat((CodeProjectEntity p) ->TOKEN.equals(cipher.decrypt(p.getGitTokenCipher()))));
    }

    @Test
    void updateWithMaskedTokenKeepsExistingCipher() {
        CodeProjectEntity existing = project();
        existing.setId(7L);
        existing.setGitTokenCipher(cipher.encrypt(TOKEN));
        when(mapper.selectById(7L)).thenReturn(existing);

        CodeProjectEntity patch = new CodeProjectEntity();
        patch.setGitToken("gl****mnop");
        service.update(7L, patch);

        verify(mapper).updateById(argThat((CodeProjectEntity p) ->TOKEN.equals(cipher.decrypt(p.getGitTokenCipher()))));
    }

    @Test
    void updateWithEmptyStringClearsCredential() {
        CodeProjectEntity existing = project();
        existing.setId(7L);
        existing.setGitTokenCipher(cipher.encrypt(TOKEN));
        when(mapper.selectById(7L)).thenReturn(existing);

        CodeProjectEntity patch = new CodeProjectEntity();
        patch.setGitToken("");
        service.update(7L, patch);

        verify(mapper).updateById(argThat((CodeProjectEntity p) ->p.getGitTokenCipher() == null));
    }

    @Test
    void updateWithPlaintextRotatesCipher() {
        CodeProjectEntity existing = project();
        existing.setId(7L);
        existing.setGitTokenCipher(cipher.encrypt(TOKEN));
        when(mapper.selectById(7L)).thenReturn(existing);

        CodeProjectEntity patch = new CodeProjectEntity();
        patch.setGitUsername("new-bot");
        patch.setGitToken("glpat-rotated-token-1234");
        service.update(7L, patch);

        verify(mapper).updateById(argThat((CodeProjectEntity p) ->"new-bot".equals(p.getGitUsername())
                && "glpat-rotated-token-1234".equals(cipher.decrypt(p.getGitTokenCipher()))));
    }

    @Test
    void missingEncryptKeyRejectsWrite() {
        CodeProjectService noKey = new CodeProjectService(mapper, agentService, domains,
                new CredentialCipher("", ""));
        when(mapper.selectOne(any(Wrapper.class))).thenReturn(null);

        aiworkerException error = assertThrows(aiworkerException.class,
                () -> noKey.create(project(), TOKEN));
        assertTrue(error.getMessage().contains("AIWORKER_CREDENTIAL_ENCRYPT_KEY"));
        verify(mapper, never()).insert(any(CodeProjectEntity.class));
    }
}
