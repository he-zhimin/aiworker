package com.aiworker.wiki.repository;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import com.aiworker.wiki.model.WikiPipelineDefinitionEntity;

/**
 * Mapper for {@link WikiPipelineDefinitionEntity}.
 *
 * @author aiworker Team
 */
@Mapper
public interface WikiPipelineDefinitionMapper extends BaseMapper<WikiPipelineDefinitionEntity> {
}
