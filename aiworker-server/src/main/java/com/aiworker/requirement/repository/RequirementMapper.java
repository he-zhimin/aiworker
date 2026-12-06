package com.aiworker.requirement.repository;

import com.aiworker.requirement.model.RequirementEntity;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;

@Mapper
public interface RequirementMapper extends BaseMapper<RequirementEntity> {
}
