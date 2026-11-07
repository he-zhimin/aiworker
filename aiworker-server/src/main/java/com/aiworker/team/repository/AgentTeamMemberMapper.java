package com.aiworker.team.repository;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import com.aiworker.team.model.AgentTeamMemberEntity;

/**
 * Team membership mapper.
 *
 * @author aiworker Team
 */
@Mapper
public interface AgentTeamMemberMapper extends BaseMapper<AgentTeamMemberEntity> {
}
