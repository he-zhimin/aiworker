package com.aiworker.workflow.quality;

import com.aiworker.sandbox.SandboxProperties;
import com.aiworker.sandbox.SandboxService;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Registers the sandbox-backed gate executor only when the sandbox is
 * enabled. With no executor bean, {@link QualityGateEvaluator} fails
 * closed instead of running commands on the host.
 */
@Configuration(proxyBeanMethods = false)
public class QualityGateSandboxConfiguration {

    @Bean
    @ConditionalOnProperty(prefix = "aiworker.sandbox", name = "enabled", havingValue = "true")
    public GateCommandExecutor sandboxGateCommandExecutor(SandboxService sandbox,
                                                         SandboxProperties properties) {
        return new SandboxGateCommandExecutor(sandbox, properties);
    }
}
