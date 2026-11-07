package com.aiworker.approval.repository;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import com.aiworker.approval.model.ToolApprovalEntity;

@Mapper
public interface ToolApprovalMapper extends BaseMapper<ToolApprovalEntity> {
}
