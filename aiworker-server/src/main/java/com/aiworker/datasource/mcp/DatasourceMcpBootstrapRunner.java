package com.aiworker.datasource.mcp;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

/**
 * Reconciles datasource MCP rows before {@code McpServerBootstrapRunner}
 * (@Order 200) initializes external connections, so the runtime callback
 * provider and the agent picker see the same rows on the first request.
 */
@Slf4j
@Component
@Order(190)
@RequiredArgsConstructor
public class DatasourceMcpBootstrapRunner implements ApplicationRunner {

    private final DatasourceMcpSyncService syncService;

    @Override
    public void run(ApplicationArguments args) {
        try {
            syncService.syncAll();
        } catch (Exception e) {
            log.error("Datasource MCP initialization failed (non-fatal): {}", e.getMessage(), e);
        }
    }
}
