package com.aiworker.tool.repository;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import com.aiworker.tool.model.ToolEntity;

/**
 * 工具 Mapper
 *
 * @author aiworker Team
 */
@Mapper
public interface ToolMapper extends BaseMapper<ToolEntity> {
}
