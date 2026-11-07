package com.aiworker.workflow.repository;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import com.aiworker.workflow.model.WorkflowRunEntity;

@Mapper
public interface WorkflowRunMapper extends BaseMapper<WorkflowRunEntity> {
}
