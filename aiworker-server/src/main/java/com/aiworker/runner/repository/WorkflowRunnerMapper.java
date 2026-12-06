package com.aiworker.runner.repository;

import com.aiworker.runner.model.WorkflowRunnerEntity;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;

@Mapper
public interface WorkflowRunnerMapper extends BaseMapper<WorkflowRunnerEntity> {
}
