package com.aiworker.sandbox;

import com.aiworker.i18n.I18nService;
import com.aiworker.tool.builtin.ShellExecuteTool;
import com.aiworker.tool.document.GeneratedFileCache;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

class SandboxWiringTest {

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(SandboxAutoConfiguration.class))
            .withBean(I18nService.class, () -> mock(I18nService.class))
            .withBean(GeneratedFileCache.class, () -> mock(GeneratedFileCache.class))
            .withBean(ShellExecuteTool.class);

    @Test
    void disabledSandboxStillCreatesShellToolWithoutDockerService() {
        contextRunner.run(context -> {
            assertThat(context).hasSingleBean(ShellExecuteTool.class);
            assertThat(context).doesNotHaveBean(SandboxService.class);
        });
    }

    @Test
    void enabledSandboxCreatesDockerService() {
        contextRunner.withPropertyValues("aiworker.sandbox.enabled=true").run(context -> {
            assertThat(context).hasSingleBean(ShellExecuteTool.class);
            assertThat(context).hasSingleBean(SandboxService.class);
        });
    }
}
