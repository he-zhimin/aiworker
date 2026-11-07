package com.aiworker.team.repository;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import com.aiworker.team.model.AgentTeamEntity;

/**
 * Agent team mapper.
 *
 * @author aiworker Team
 */
@Mapper
public interface AgentTeamMapper extends BaseMapper<AgentTeamEntity> {
}
