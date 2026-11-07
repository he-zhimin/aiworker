package com.aiworker.goal.repository;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import com.aiworker.goal.model.GoalEventEntity;

/**
 * MyBatis Plus mapper for {@link GoalEventEntity}.
 */
@Mapper
public interface GoalEventMapper extends BaseMapper<GoalEventEntity> {
}
