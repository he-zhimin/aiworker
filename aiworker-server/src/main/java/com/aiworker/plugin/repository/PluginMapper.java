package com.aiworker.plugin.repository;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import com.aiworker.plugin.model.PluginEntity;

/**
 * MyBatis Plus mapper for aiworker_plugin table.
 *
 * @author aiworker Team
 */
@Mapper
public interface PluginMapper extends BaseMapper<PluginEntity> {
}
