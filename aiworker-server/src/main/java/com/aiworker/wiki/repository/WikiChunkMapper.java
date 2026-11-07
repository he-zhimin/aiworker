package com.aiworker.wiki.repository;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import com.aiworker.wiki.model.WikiChunkEntity;

/**
 * Wiki chunk 数据访问层
 *
 * @author aiworker Team
 */
@Mapper
public interface WikiChunkMapper extends BaseMapper<WikiChunkEntity> {
}
