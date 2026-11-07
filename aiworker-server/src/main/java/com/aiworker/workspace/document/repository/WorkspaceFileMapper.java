package com.aiworker.workspace.document.repository;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import com.aiworker.workspace.document.model.WorkspaceFileEntity;

/**
 * 工作区文件 Mapper
 *
 * @author aiworker Team
 */
@Mapper
public interface WorkspaceFileMapper extends BaseMapper<WorkspaceFileEntity> {
}
