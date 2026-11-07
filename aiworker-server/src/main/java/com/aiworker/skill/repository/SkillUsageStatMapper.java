package com.aiworker.skill.repository;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import com.aiworker.skill.usage.SkillUsageStatEntity;

@Mapper
public interface SkillUsageStatMapper extends BaseMapper<SkillUsageStatEntity> {
}
