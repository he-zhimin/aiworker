package com.aiworker.datasource.mcp;

import cn.hutool.json.JSONArray;
import cn.hutool.json.JSONObject;

import java.util.List;

/**
 * Names and descriptions of the three tools every datasource MCP server
 * exposes. The sync service writes the same specs into
 * {@code aiworker_mcp_server.tools_cache_json} so the agent picker and the
 * runtime callback provider cannot drift apart.
 */
public final class DatasourceMcpTools {

    public static final String LIST_TABLES = "list_tables";
    public static final String DESCRIBE_TABLE = "describe_table";
    public static final String EXECUTE_SQL = "execute_sql";

    public record ToolSpec(String name, String description) {}

    private DatasourceMcpTools() {}

    public static List<ToolSpec> specs(String datasourceName) {
        String label = datasourceName == null || datasourceName.isBlank()
                ? "已绑定数据源" : datasourceName;
        return List.of(
                new ToolSpec(LIST_TABLES,
                        "在数据源「" + label + "」中列出表。tableName 可选，作为表名子串过滤。"),
                new ToolSpec(DESCRIBE_TABLE,
                        "查看数据源「" + label + "」中指定表的列名、类型和注释。"),
                new ToolSpec(EXECUTE_SQL,
                        "在数据源「" + label + "」上执行只读 SELECT 查询。"
                                + "禁止 INSERT/UPDATE/DELETE 等写操作；系统自动加 LIMIT 500，超时 30 秒。"
                                + "该工具已固定到本数据源，不要也不能传入 datasourceId。")
        );
    }

    public static String cacheJson(String datasourceName) {
        JSONArray rows = new JSONArray();
        for (ToolSpec spec : specs(datasourceName)) {
            JSONObject row = new JSONObject();
            row.set("name", spec.name());
            row.set("description", spec.description());
            row.set("inputSchema", "{}");
            rows.add(row);
        }
        return rows.toString();
    }
}
