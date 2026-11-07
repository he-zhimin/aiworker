package com.aiworker.wiki.repository;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import com.aiworker.wiki.model.WikiKnowledgeBaseEntity;

/**
 * Wiki 知识库 Mapper
 *
 * @author aiworker Team
 */
@Mapper
public interface WikiKnowledgeBaseMapper extends BaseMapper<WikiKnowledgeBaseEntity> {
}
