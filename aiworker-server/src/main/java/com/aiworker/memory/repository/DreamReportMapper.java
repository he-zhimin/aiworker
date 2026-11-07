package com.aiworker.memory.repository;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import com.aiworker.memory.model.DreamReportEntity;

/**
 * Mapper for aiworker_dream_report table.
 *
 * @author aiworker Team
 */
@Mapper
public interface DreamReportMapper extends BaseMapper<DreamReportEntity> {
}
