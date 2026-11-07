package com.aiworker.workflow.repository;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import com.aiworker.workflow.model.WorkflowRevisionEntity;

@Mapper
public interface WorkflowRevisionMapper extends BaseMapper<WorkflowRevisionEntity> {
}
