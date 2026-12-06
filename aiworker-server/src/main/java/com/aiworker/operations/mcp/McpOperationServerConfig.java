package com.aiworker.operations.mcp;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.modelcontextprotocol.common.McpTransportContext;
import io.modelcontextprotocol.json.jackson2.JacksonMcpJsonMapper;
import io.modelcontextprotocol.server.McpServer;
import io.modelcontextprotocol.server.McpSyncServer;
import io.modelcontextprotocol.server.transport.HttpServletStreamableServerTransportProvider;
import io.modelcontextprotocol.spec.McpSchema;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.web.servlet.ServletRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.HashMap;
import java.util.Map;

@Configuration
@ConditionalOnProperty(prefix = "aiworker.operations.mcp", name = "enabled", havingValue = "true")
public class McpOperationServerConfig {

    @Bean
    public HttpServletStreamableServerTransportProvider mcpServletTransport(ObjectMapper objectMapper) {
        return HttpServletStreamableServerTransportProvider.builder()
                .jsonMapper(new JacksonMcpJsonMapper(objectMapper))
                // Origin 限制由部署侧代理控制；认证由 Spring Security + McpCallerResolver 双重保证。
                .securityValidator(headers -> { })
                .contextExtractor(request -> {
                    Map<String, Object> values = new HashMap<>();
                    values.put(McpCallerResolver.AUTHORIZATION, request.getHeader("Authorization"));
                    values.put(McpCallerResolver.WORKSPACE, request.getHeader("X-Workspace-Id"));
                    values.put(McpCallerResolver.REMOTE_ADDRESS, request.getRemoteAddr());
                    return McpTransportContext.create(values);
                })
                .build();
    }

    @Bean
    public ServletRegistrationBean<HttpServletStreamableServerTransportProvider> mcpServletRegistration(
            HttpServletStreamableServerTransportProvider provider, McpOperationProperties properties) {
        return new ServletRegistrationBean<>(provider, properties.getPath());
    }

    @Bean(destroyMethod = "closeGracefully")
    public McpSyncServer operationMcpServer(HttpServletStreamableServerTransportProvider provider,
                                            OperationMcpBridge bridge,
                                            McpCallerResolver callers,
                                            McpOperationProperties properties) {
        return McpServer.sync(provider)
                .serverInfo(properties.getServerName(), properties.getServerVersion())
                .capabilities(McpSchema.ServerCapabilities.builder().tools(true).build())
                .tools(bridge.toolSpecifications(callers::resolve))
                .build();
    }
}
