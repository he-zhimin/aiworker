package com.aiworker.tool.builtin;

import com.aiworker.i18n.I18nService;
import com.aiworker.sandbox.SandboxProperties;
import com.aiworker.tool.document.GeneratedFileCache;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

class ShellExecuteToolTrustModeTest {

    @Test
    void sandboxOnlyWithoutSandboxFailsClosedWithoutHostSideEffects() throws Exception {
        SandboxProperties props = new SandboxProperties();
        props.setTrustMode(SandboxProperties.TrustMode.SandboxOnly);
        ShellExecuteTool tool = new ShellExecuteTool(
                mock(I18nService.class), mock(GeneratedFileCache.class),
                (com.aiworker.sandbox.SandboxService) null, props);

        Path marker = Files.createTempDirectory("trust-mode").resolve("marker.txt");
        Files.deleteIfExists(marker);

        String result = tool.execute_shell_command("echo x > \"" + marker + "\"", 5, null);

        assertTrue(result.contains("trustMode=sandbox-only"), result);
        assertTrue(result.contains("sandboxEnabled=false"), result);
        assertFalse(Files.exists(marker), "host process must not run under sandbox-only");
    }
}
