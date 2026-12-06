package com.aiworker.operations.mcp;

import com.aiworker.operations.OperationCaller;
import io.modelcontextprotocol.json.McpJsonMapper;
import io.modelcontextprotocol.server.McpServer;
import io.modelcontextprotocol.server.McpSyncServer;
import io.modelcontextprotocol.server.transport.StdioServerTransportProvider;
import io.modelcontextprotocol.spec.McpSchema;

import java.io.InputStream;
import java.io.OutputStream;

public final class StdioMcpServer {

    private StdioMcpServer() {
    }

    public static McpSyncServer start(OperationMcpBridge bridge, OperationCaller caller,
                                      McpJsonMapper mapper, InputStream in, OutputStream out,
                                      String name, String version) {
        StdioServerTransportProvider transport = new StdioServerTransportProvider(mapper, in, out);
        return McpServer.sync(transport)
                .serverInfo(name, version)
                .capabilities(McpSchema.ServerCapabilities.builder().tools(true).build())
                .tools(bridge.toolSpecifications(context -> caller))
                .build();
    }
}
