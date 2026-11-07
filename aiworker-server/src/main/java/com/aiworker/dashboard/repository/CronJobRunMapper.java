package com.aiworker.dashboard.repository;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import com.aiworker.dashboard.model.CronJobRunEntity;

@Mapper
public interface CronJobRunMapper extends BaseMapper<CronJobRunEntity> {
}
