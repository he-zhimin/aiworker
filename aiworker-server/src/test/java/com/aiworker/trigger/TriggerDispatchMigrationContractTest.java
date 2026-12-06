package com.aiworker.trigger;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TriggerDispatchMigrationContractTest {

    @Test
    void mysqlEventIdUsesCaseSensitiveNoPadCollation() throws IOException {
        String migration = read("/db/migration/mysql/V209__trigger_dispatch_dedup.sql");
        assertTrue(migration.contains("COLLATE utf8mb4_0900_bin"),
                "global event IDs must stay case- and trailing-space-sensitive on MySQL 8");
    }

    @Test
    void allDatabasesKeepTheGlobalEventIdUnique() throws IOException {
        for (String database : new String[] {"h2", "mysql", "kingbase"}) {
            String migration = read("/db/migration/" + database + "/V209__trigger_dispatch_dedup.sql");
            assertTrue(migration.contains("UNIQUE (event_id)"), database);
        }
    }

    private static String read(String resource) throws IOException {
        try (var stream = TriggerDispatchMigrationContractTest.class.getResourceAsStream(resource)) {
            assertNotNull(stream, resource);
            return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
