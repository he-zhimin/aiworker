package com.aiworker.memory.repository;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import com.aiworker.memory.model.MemoryRecallEntity;

/**
 * 记忆召回追踪 Mapper
 *
 * @author aiworker Team
 */
@Mapper
public interface MemoryRecallMapper extends BaseMapper<MemoryRecallEntity> {
}
