package com.aiworker.workflow.telemetry.repository;

import com.aiworker.workflow.telemetry.model.RunTelemetryEntity;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;

@Mapper
public interface RunTelemetryMapper extends BaseMapper<RunTelemetryEntity> {
}
