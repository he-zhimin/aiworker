package com.aiworker.agent.binding.repository;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import com.aiworker.agent.binding.model.AgentSkillBinding;

@Mapper
public interface AgentSkillBindingMapper extends BaseMapper<AgentSkillBinding> {
}
