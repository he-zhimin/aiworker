package com.aiworker.codeproject.repository;

import com.aiworker.codeproject.model.CodeProjectEntity;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;

@Mapper
public interface CodeProjectMapper extends BaseMapper<CodeProjectEntity> {
}
