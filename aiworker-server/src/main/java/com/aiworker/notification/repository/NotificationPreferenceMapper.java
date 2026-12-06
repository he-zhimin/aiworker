package com.aiworker.notification.repository;

import com.aiworker.notification.model.NotificationPreferenceEntity;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;

@Mapper
public interface NotificationPreferenceMapper extends BaseMapper<NotificationPreferenceEntity> {
}
