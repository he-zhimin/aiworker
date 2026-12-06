package com.aiworker.operations.mcp;

import com.aiworker.auth.model.UserEntity;
import com.aiworker.auth.pat.PersonalAccessTokenService;
import com.aiworker.auth.service.AuthService;
import com.aiworker.exception.aiworkerException;
import com.aiworker.operations.OperationCaller;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class StdioCallerFileTest {

    @TempDir
    Path dir;

    @Test
    void loadsTokenAndWorkspace() throws Exception {
        Path file = dir.resolve("mcp-token.json");
        Files.writeString(file, "{\"token\":\"mc_abc\",\"workspaceId\":9}");
        McpCallerResolver resolver = mock(McpCallerResolver.class);
        UserEntity user = new UserEntity();
        user.setId(42L);
        user.setUsername("alice");
        user.setRole("user");
        user.setEnabled(true);
        when(resolver.verifyToken("mc_abc")).thenReturn(user);

        OperationCaller caller = StdioCallerFile.load(file, resolver);
        assertEquals(9L, caller.workspaceId());
        assertEquals(42L, caller.userId());
        assertEquals("mcp-stdio", caller.channel());
    }

    @Test
    void missingFileFailsWithPath() {
        aiworkerException e = assertThrows(aiworkerException.class,
                () -> StdioCallerFile.load(dir.resolve("nope.json"), mock(McpCallerResolver.class)));
        assertTrue(e.getMessage().contains("nope.json"));
    }

    @Test
    void blankTokenIsRejected() throws Exception {
        Path file = dir.resolve("empty.json");
        Files.writeString(file, "{\"token\":\"\",\"workspaceId\":9}");
        aiworkerException e = assertThrows(aiworkerException.class,
                () -> StdioCallerFile.load(file, mock(McpCallerResolver.class)));
        assertTrue(e.getMessage().contains("token"));
    }
}
