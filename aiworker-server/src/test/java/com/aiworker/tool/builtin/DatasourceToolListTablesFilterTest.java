package com.aiworker.tool.builtin;

import com.aiworker.datasource.model.DatasourceEntity;
import com.aiworker.datasource.service.DatasourceConnectionManager;
import com.aiworker.datasource.service.DatasourceService;
import com.fasterxml.jackson.databind.json.JsonMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.Statement;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * list_tables name filter: narrow the metadata query so large schemas do not
 * get spilled/truncated into a preview that invites table-name fabrication.
 */
class DatasourceToolListTablesFilterTest {

    private static class Fixture {
        final Connection connection = mock(Connection.class);
        final Statement statement = mock(Statement.class);
    }

    private DatasourceEntity datasource(String dbType) {
        DatasourceEntity ds = new DatasourceEntity();
        ds.setId(1L);
        ds.setDbType(dbType);
        ds.setDatabaseName("supplier_cooperate");
        ds.setSchemaName("public");
        return ds;
    }

    private Fixture fixture(String label) throws Exception {
        Fixture f = new Fixture();
        ResultSet resultSet = mock(ResultSet.class);
        ResultSetMetaData metadata = mock(ResultSetMetaData.class);
        when(f.connection.createStatement()).thenReturn(f.statement);
        when(f.statement.executeQuery(anyString())).thenReturn(resultSet);
        when(resultSet.getMetaData()).thenReturn(metadata);
        when(metadata.getColumnCount()).thenReturn(1);
        when(metadata.getColumnLabel(1)).thenReturn(label);
        when(resultSet.next()).thenReturn(false);
        return f;
    }

    @Test
    @DisplayName("list_tables applies a MySQL table-name substring filter")
    void mysqlNameFilter() throws Exception {
        DatasourceService service = mock(DatasourceService.class);
        DatasourceConnectionManager manager = mock(DatasourceConnectionManager.class);
        Fixture f = fixture("TABLE_NAME");
        when(service.getDecrypted(1L)).thenReturn(datasource("mysql"));
        when(manager.getConnection(org.mockito.ArgumentMatchers.any(DatasourceEntity.class)))
                .thenReturn(f.connection);
        DatasourceTool tool = new DatasourceTool(service, manager, JsonMapper.builder().build());

        tool.query_datasource("list_tables", 1L, "ext_category_auto_inquiry");

        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        verify(f.statement).executeQuery(sql.capture());
        assertTrue(sql.getValue().contains("INSTR(LOWER(TABLE_NAME)"),
                "expected a substring filter, got: " + sql.getValue());
        assertTrue(sql.getValue().contains("ext_category_auto_inquiry"));
    }

    @Test
    @DisplayName("unsafe filter is rejected before any SQL is executed")
    void unsafeFilterRejected() {
        DatasourceService service = mock(DatasourceService.class);
        DatasourceConnectionManager manager = mock(DatasourceConnectionManager.class);
        when(service.getDecrypted(1L)).thenReturn(datasource("mariadb"));
        DatasourceTool tool = new DatasourceTool(service, manager, JsonMapper.builder().build());

        String out = tool.query_datasource("list_tables", 1L, "x' OR 1=1 --");

        assertTrue(out.contains("Invalid SQL identifier"));
        verifyNoInteractions(manager);
    }

    @Test
    @DisplayName("unfiltered list_tables keeps the legacy query shape")
    void noFilterKeepsLegacyQuery() throws Exception {
        DatasourceService service = mock(DatasourceService.class);
        DatasourceConnectionManager manager = mock(DatasourceConnectionManager.class);
        Fixture f = fixture("table_name");
        when(service.getDecrypted(1L)).thenReturn(datasource("postgresql"));
        when(manager.getConnection(org.mockito.ArgumentMatchers.any(DatasourceEntity.class)))
                .thenReturn(f.connection);
        DatasourceTool tool = new DatasourceTool(service, manager, JsonMapper.builder().build());

        tool.query_datasource("list_tables", 1L, null);

        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        verify(f.statement).executeQuery(sql.capture());
        assertTrue(sql.getValue().contains("information_schema.tables"));
        assertFalse(sql.getValue().contains("POSITION("));
    }
}
