package com.aiworker.tool.mcp.repository;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import com.aiworker.tool.mcp.model.McpServerEntity;

/**
 * MCP Server Mapper
 *
 * @author aiworker Team
 */
@Mapper
public interface McpServerMapper extends BaseMapper<McpServerEntity> {
}
