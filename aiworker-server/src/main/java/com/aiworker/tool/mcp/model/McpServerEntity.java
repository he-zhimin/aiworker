package com.aiworker.tool.mcp.model;

import com.baomidou.mybatisplus.annotation.*;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * MCP Server 配置实体
 * <p>
 * 表示一个外部 MCP 服务器的连接配置，一个 server 可暴露多个 tools。
 * 独立于 aiworker_tool 表，因为 server 是工具来源配置，tool 是工具展示元数据。
 *
 * @author aiworker Team
 */
@Data
@TableName("aiworker_mcp_server")
public class McpServerEntity {

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;

    /** 服务器名称（唯一标识） */
    private String name;

    /** 描述 */
    private String description;

    public static final String SERVER_TYPE_EXTERNAL = "external";
    public static final String SERVER_TYPE_DATASOURCE = "datasource";
    /** In-process server, no transport/socket; tools are built from local beans. */
    public static final String TRANSPORT_INTERNAL = "internal";

    /** 传输协议：stdio / streamable_http / sse / internal */
    private String transport;

    /**
     * Server origin: {@code external} (admin-configured) or {@code datasource}
     * (auto-managed one-row-per-datasource MCP server). Datasource rows are
     * read-only through the MCP admin API and enabled/disabled by the
     * datasource itself.
     */
    private String serverType;

    /** Owning {@code aiworker_datasource.id}; null for external servers. */
    private Long datasourceId;

    /**
     * When true the server's tools are excluded from every agent's global
     * default tool set and only become callable after the agent explicitly
     * binds them. Datasource servers set this so per-employee datasource
     * isolation cannot be bypassed by an unrestricted agent.
     */
    private Boolean exclusiveBinding;

    /** 远端 URL（http/sse 类型使用） */
    private String url;

    /** HTTP 请求头 JSON（如 {"Authorization": "Bearer xxx"}） */
    private String headersJson;

    /** 启动命令（stdio 类型使用） */
    private String command;

    /** 命令参数 JSON 数组（如 ["-y", "@modelcontextprotocol/server-filesystem"]） */
    private String argsJson;

    /** 环境变量 JSON（如 {"API_KEY": "xxx"}） */
    private String envJson;

    /** 工作目录（stdio 类型使用） */
    private String cwd;

    /** 是否启用 */
    private Boolean enabled;

    /** 连接超时（秒） */
    private Integer connectTimeoutSeconds;

    /** 读取超时（秒） */
    private Integer readTimeoutSeconds;

    /** 最后连接状态：connected / disconnected / error */
    private String lastStatus;

    /** 最后错误信息 */
    private String lastError;

    /** 最后成功连接时间 */
    private LocalDateTime lastConnectedTime;

    /** 远端暴露的工具数量 */
    private Integer toolCount;

    /**
     * Last successful {@code listTools()} response, serialized as a JSON
     * array of {@code {name, description, inputSchema}} entries. Refreshed
     * by {@code McpServerService} after every successful (re)connect; never
     * cleared on failure so the picker keeps working while the upstream
     * server is briefly unavailable. Reverse-lookup of a prefixed callback
     * name to its raw tool name reads from this column.
     */
    @TableField(value = "tools_cache_json", updateStrategy = FieldStrategy.ALWAYS)
    private String toolsCacheJson;

    /** Wall-clock timestamp of the last successful tools-cache write. */
    private LocalDateTime toolsCacheUpdatedAt;

    /** 是否系统内置 */
    private Boolean builtin;

    /**
     * Progressive disclosure tier for the whole server's tool group:
     * {@code core} (always advertised) or {@code extension} (hidden behind the
     * extension-tools catalog until {@code enable_tool} activates an individual
     * tool). Defaults to {@code core} so MCP tools stay directly callable; an
     * admin can move a noisy server to {@code extension} to keep it out of every
     * agent's tool schema until needed.
     */
    private String disclosureTier;

    @TableField(fill = FieldFill.INSERT)
    private LocalDateTime createTime;

    @TableField(fill = FieldFill.INSERT_UPDATE)
    private LocalDateTime updateTime;

    private Integer deleted;

    public static boolean isDatasourceServer(McpServerEntity server) {
        return server != null && SERVER_TYPE_DATASOURCE.equals(server.getServerType());
    }

    public static boolean isInternalTransport(McpServerEntity server) {
        return server != null && TRANSPORT_INTERNAL.equals(server.getTransport());
    }

    /** Auto-managed rows are read-only through the MCP admin API. */
    public static boolean isManaged(McpServerEntity server) {
        return isDatasourceServer(server) || isInternalTransport(server);
    }
}
