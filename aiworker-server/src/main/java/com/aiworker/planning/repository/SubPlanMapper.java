package com.aiworker.planning.repository;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import com.aiworker.planning.model.SubPlanEntity;

/**
 * 子计划 Mapper
 *
 * @author aiworker Team
 */
@Mapper
public interface SubPlanMapper extends BaseMapper<SubPlanEntity> {
}
