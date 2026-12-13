package com.aiworker.codeproject.api;

import com.aiworker.codeproject.model.CodeProjectEntity;
import com.aiworker.codeproject.service.CodeProjectService;
import com.aiworker.common.result.R;
import com.aiworker.security.credentials.CredentialCipher;
import com.aiworker.workspace.core.config.WorkspaceDefaults;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class CodeProjectControllerCredentialTest {

    private static final String KEY = "0123456789abcdef0123456789abcdef";
    private static final String TOKEN = "glpat-abcdefghijklmnop";

    private final CodeProjectService service = mock(CodeProjectService.class);
    private final CredentialCipher cipher = new CredentialCipher("", KEY);
    private final CodeProjectController controller = new CodeProjectController(service, cipher);
    private final ObjectMapper json = new ObjectMapper();

    @Test
    void getNeverExposesCipherOrPlaintext() throws Exception {
        CodeProjectEntity entity = new CodeProjectEntity();
        entity.setId(7L);
        entity.setName("repo");
        entity.setGitUsername("bot");
        entity.setGitTokenCipher(cipher.encrypt(TOKEN));
        long workspaceId = WorkspaceDefaults.orDefault(null);
        when(service.requireInWorkspace(7L, workspaceId)).thenReturn(entity);

        R<CodeProjectView> response = controller.get(7L, null);

        assertEquals(200, response.getCode());
        assertEquals("gl****mnop", response.getData().getGitTokenMasked());
        assertTrue(response.getData().getGitCredentialConfigured());
        String body = json.writeValueAsString(response);
        assertFalse(body.contains("gitTokenCipher"), body);
        assertFalse(body.contains("gitToken\""), body);
        assertFalse(body.contains(TOKEN), body);
    }
}
