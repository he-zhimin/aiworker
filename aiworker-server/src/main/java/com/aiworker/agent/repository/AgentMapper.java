package com.aiworker.agent.repository;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import com.aiworker.agent.model.AgentEntity;

/**
 * Agent 数据访问层
 *
 * @author aiworker Team
 */
@Mapper
public interface AgentMapper extends BaseMapper<AgentEntity> {
}
