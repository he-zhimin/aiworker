package com.aiworker.team.repository;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import com.aiworker.team.model.TeamTaskEntity;

/**
 * Team task board mapper.
 *
 * @author aiworker Team
 */
@Mapper
public interface TeamTaskMapper extends BaseMapper<TeamTaskEntity> {
}
