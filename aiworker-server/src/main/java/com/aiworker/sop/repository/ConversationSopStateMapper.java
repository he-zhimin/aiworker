package com.aiworker.sop.repository;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import com.aiworker.sop.model.ConversationSopStateEntity;

@Mapper
public interface ConversationSopStateMapper extends BaseMapper<ConversationSopStateEntity> {
}