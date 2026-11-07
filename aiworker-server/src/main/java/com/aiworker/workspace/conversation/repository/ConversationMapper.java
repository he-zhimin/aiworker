package com.aiworker.workspace.conversation.repository;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import com.aiworker.workspace.conversation.model.ConversationEntity;

/**
 * 会话 Mapper
 *
 * @author aiworker Team
 */
@Mapper
public interface ConversationMapper extends BaseMapper<ConversationEntity> {
}
