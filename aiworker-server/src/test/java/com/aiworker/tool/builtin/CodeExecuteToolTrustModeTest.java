package com.aiworker.tool.builtin;

import com.aiworker.agent.context.AgentWorkspaceResolver;
import com.aiworker.sandbox.SandboxProperties;
import com.aiworker.skill.runtime.SkillRuntimeService;
import com.aiworker.skill.runtime.SkillScriptExecutionService;
import com.aiworker.skill.secret.SkillSecretService;
import com.aiworker.tool.document.GeneratedFileCache;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

class CodeExecuteToolTrustModeTest {

    @Test
    void sandboxOnlyDisablesInlineExecutionBecauseNoSandboxPathExists() throws Exception {
        SkillScriptExecutionService executionService = mock(SkillScriptExecutionService.class);
        CodeExecuteTool tool = new CodeExecuteTool(
                mock(SkillRuntimeService.class), mock(AgentWorkspaceResolver.class), executionService,
                mock(SkillSecretService.class), new ObjectMapper(), mock(GeneratedFileCache.class));
        SandboxProperties props = new SandboxProperties();
        props.setTrustMode(SandboxProperties.TrustMode.SandboxOnly);
        tool.sandboxProperties = props;

        Path marker = Files.createTempDirectory("code-trust-mode").resolve("marker.txt");
        Files.deleteIfExists(marker);

        String result = tool.execute_code("bash", "echo x > \"" + marker + "\"", null, null, 5, null);

        assertTrue(result.contains("trustMode=sandbox-only"), result);
        assertTrue(result.contains("tool=execute_code"), result);
        assertFalse(Files.exists(marker), "inline host execution must not run under sandbox-only");
        verifyNoInteractions(executionService);
    }
}
