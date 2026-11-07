package com.aiworker.channel.repository;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import com.aiworker.channel.model.ChannelSessionEntity;

/**
 * 渠道会话 Mapper
 *
 * @author aiworker Team
 */
@Mapper
public interface ChannelSessionMapper extends BaseMapper<ChannelSessionEntity> {
}
