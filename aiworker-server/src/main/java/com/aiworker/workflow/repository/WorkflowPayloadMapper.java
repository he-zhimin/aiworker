package com.aiworker.workflow.repository;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import com.aiworker.workflow.model.WorkflowPayloadEntity;

@Mapper
public interface WorkflowPayloadMapper extends BaseMapper<WorkflowPayloadEntity> {
}
