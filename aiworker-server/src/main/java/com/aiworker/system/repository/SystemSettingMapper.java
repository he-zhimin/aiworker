package com.aiworker.system.repository;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import com.aiworker.system.model.SystemSettingEntity;

@Mapper
public interface SystemSettingMapper extends BaseMapper<SystemSettingEntity> {
}
