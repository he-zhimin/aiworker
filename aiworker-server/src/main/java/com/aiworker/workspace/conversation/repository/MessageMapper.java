package com.aiworker.workspace.conversation.repository;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import com.aiworker.workspace.conversation.model.MessageEntity;

/**
 * 消息数据访问层
 *
 * @author aiworker Team
 */
@Mapper
public interface MessageMapper extends BaseMapper<MessageEntity> {
}
