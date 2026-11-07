package com.aiworker.datasource.repository;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import com.aiworker.datasource.model.DatasourceEntity;

/**
 * 数据源 Mapper
 *
 * @author aiworker Team
 */
@Mapper
public interface DatasourceMapper extends BaseMapper<DatasourceEntity> {
}
