package com.aiworker.trigger.repository;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import com.aiworker.trigger.model.TriggerEventEntity;

@Mapper
public interface TriggerEventMapper extends BaseMapper<TriggerEventEntity> {
}
