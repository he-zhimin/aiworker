package com.aiworker.wiki.discovery.repository;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import com.aiworker.wiki.discovery.model.WikiDiscoverySuggestionEntity;

@Mapper
public interface WikiDiscoverySuggestionMapper extends BaseMapper<WikiDiscoverySuggestionEntity> {
}