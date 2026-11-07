package com.aiworker.wiki.repository;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import com.aiworker.wiki.model.WikiPipelineStepRunEntity;

/**
 * Mapper for {@link WikiPipelineStepRunEntity}.
 *
 * @author aiworker Team
 */
@Mapper
public interface WikiPipelineStepRunMapper extends BaseMapper<WikiPipelineStepRunEntity> {
}
