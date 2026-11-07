package com.aiworker.workspace.core.repository;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import com.aiworker.workspace.core.model.WorkspaceMemberEntity;

/**
 * 工作区成员 Mapper
 *
 * @author aiworker Team
 */
@Mapper
public interface WorkspaceMemberMapper extends BaseMapper<WorkspaceMemberEntity> {
}
