package com.aiworker.workflow.runtime;

import com.aiworker.workflow.quality.GateCommandExecutor;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;

@TestConfiguration
public class StubGateCommandExecutorConfig {

    @Bean
    @Primary
    public GateCommandExecutor stubGateCommandExecutor() {
        return new StubGateCommandExecutor();
    }
}
