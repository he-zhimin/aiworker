package com.aiworker.team.repository;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import com.aiworker.team.model.TeamTaskCommentEntity;

/**
 * Team task comment mapper.
 *
 * @author aiworker Team
 */
@Mapper
public interface TeamTaskCommentMapper extends BaseMapper<TeamTaskCommentEntity> {
}
