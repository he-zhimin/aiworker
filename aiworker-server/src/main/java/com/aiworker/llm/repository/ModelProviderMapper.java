package com.aiworker.llm.repository;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import com.aiworker.llm.model.ModelProviderEntity;

@Mapper
public interface ModelProviderMapper extends BaseMapper<ModelProviderEntity> {
}
