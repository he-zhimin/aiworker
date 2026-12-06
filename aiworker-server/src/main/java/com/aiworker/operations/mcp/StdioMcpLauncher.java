package com.aiworker.operations.mcp;

import com.aiworker.aiworkerApplication;
import com.aiworker.auth.pat.PersonalAccessTokenService;
import com.aiworker.auth.service.AuthService;
import com.aiworker.operations.OperationCaller;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.modelcontextprotocol.json.jackson2.JacksonMcpJsonMapper;
import io.modelcontextprotocol.server.McpSyncServer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;

import java.nio.file.Path;
import java.util.concurrent.CountDownLatch;

public final class StdioMcpLauncher {

    private static final Logger log = LoggerFactory.getLogger(StdioMcpLauncher.class);

    private StdioMcpLauncher() {
    }

    public static int run(String[] args) {
        ConfigurableApplicationContext context = new SpringApplicationBuilder(aiworkerApplication.class)
                .web(WebApplicationType.NONE)
                .run(args);
        try {
            McpOperationProperties properties = context.getBean(McpOperationProperties.class);
            if (properties.getStdioTokenFile().isBlank()) {
                log.error("MCP stdio mode requires aiworker.operations.mcp.stdio-token-file "
                        + "(AIWORKER_MCP_STDIO_TOKEN_FILE); refusing to start without a caller token");
                return 2;
            }
            McpCallerResolver resolver = new McpCallerResolver(
                    context.getBean(AuthService.class), context.getBean(PersonalAccessTokenService.class));
            OperationCaller caller = StdioCallerFile.load(Path.of(properties.getStdioTokenFile()), resolver);
            OperationMcpBridge bridge = context.getBean(OperationMcpBridge.class);
            McpSyncServer server = StdioMcpServer.start(bridge, caller,
                    new JacksonMcpJsonMapper(context.getBean(ObjectMapper.class)),
                    System.in, System.out, properties.getServerName(), properties.getServerVersion());
            Runtime.getRuntime().addShutdownHook(new Thread(server::closeGracefully));
            new CountDownLatch(1).await();
            return 0;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return 0;
        } finally {
            context.close();
        }
    }
}
