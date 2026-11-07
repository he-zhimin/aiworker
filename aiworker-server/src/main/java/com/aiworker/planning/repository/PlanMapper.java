package com.aiworker.planning.repository;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import com.aiworker.planning.model.PlanEntity;

/**
 * 计划 Mapper
 *
 * @author aiworker Team
 */
@Mapper
public interface PlanMapper extends BaseMapper<PlanEntity> {
}
