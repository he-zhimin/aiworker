package com.aiworker.operations.mcp;

import com.aiworker.operations.OperationCaller;
import com.aiworker.operations.OperationCatalogService;
import com.aiworker.operations.OperationDefinition;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.modelcontextprotocol.json.jackson2.JacksonMcpJsonMapper;
import io.modelcontextprotocol.server.McpSyncServer;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.OutputStream;
import java.io.PipedInputStream;
import java.io.PipedOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class StdioMcpProtocolTest {

    @Test
    void answersInitializeListAndCallOverNewlineDelimitedJson() throws Exception {
        OperationCatalogService catalog = mock(OperationCatalogService.class);
        when(catalog.definitions()).thenReturn(List.of(new OperationDefinition(
                "requirement.list", "List requirements", "desc", "viewer", false,
                Map.of("type", "object"))));
        when(catalog.invoke(any(), eq("requirement.list"), anyMap()))
                .thenReturn(List.of("r1"));

        PipedInputStream stdin = new PipedInputStream();
        OutputStream toServer = new PipedOutputStream(stdin);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        OperationMcpBridge bridge = new OperationMcpBridge(catalog, new ObjectMapper());
        McpSyncServer server = StdioMcpServer.start(bridge,
                new OperationCaller(9L, 42L, "alice", "user", "mcp-stdio", null),
                new JacksonMcpJsonMapper(new ObjectMapper()), stdin, out,
                "aiworker-test", "1.0.0");
        try {
            // 0.18.3 stdio transport declares 2024-11-05 as its only supported version, and its
            // inbound loop closes the session on EOF — feed messages one by one like a real client.
            send(toServer, "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":{"
                    + "\"protocolVersion\":\"2024-11-05\",\"capabilities\":{},"
                    + "\"clientInfo\":{\"name\":\"t\",\"version\":\"1\"}}}");
            waitFor(out, "\"protocolVersion\":\"2024-11-05\"", 5);

            send(toServer, "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}");
            send(toServer, "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"tools/list\",\"params\":{}}");
            waitFor(out, "\"id\":2", 5);
            assertTrue(out.toString(StandardCharsets.UTF_8).contains("requirement_list"));

            send(toServer, "{\"jsonrpc\":\"2.0\",\"id\":3,\"method\":\"tools/call\","
                    + "\"params\":{\"name\":\"requirement_list\",\"arguments\":{}}}");
            waitFor(out, "\"id\":3", 5);
            assertTrue(out.toString(StandardCharsets.UTF_8).contains("r1"));
        } finally {
            server.closeGracefully();
            toServer.close();
        }
    }

    private static void send(OutputStream toServer, String message) throws Exception {
        toServer.write((message + "\n").getBytes(StandardCharsets.UTF_8));
        toServer.flush();
    }

    private static void waitFor(ByteArrayOutputStream out, String marker, int seconds) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(seconds);
        while (System.nanoTime() < deadline) {
            if (out.toString(StandardCharsets.UTF_8).contains(marker)) return;
            Thread.sleep(50);
        }
        fail("timed out waiting for " + marker + ", output=" + out.toString(StandardCharsets.UTF_8));
    }
}
