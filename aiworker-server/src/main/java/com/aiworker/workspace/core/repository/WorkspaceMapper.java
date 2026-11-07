package com.aiworker.workspace.core.repository;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import com.aiworker.workspace.core.model.WorkspaceEntity;

/**
 * 工作区 Mapper
 *
 * @author aiworker Team
 */
@Mapper
public interface WorkspaceMapper extends BaseMapper<WorkspaceEntity> {
}
