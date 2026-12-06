package com.aiworker.channel.repository;

import com.aiworker.channel.model.ChannelConversationStateEntity;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;

/**
 * 渠道会话代际状态 Mapper
 *
 * @author aiworker Team
 */
@Mapper
public interface ChannelConversationStateMapper extends BaseMapper<ChannelConversationStateEntity> {
}