package com.aiworker.agent.binding.repository;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import com.aiworker.agent.binding.model.AgentToolBinding;

@Mapper
public interface AgentToolBindingMapper extends BaseMapper<AgentToolBinding> {
}
