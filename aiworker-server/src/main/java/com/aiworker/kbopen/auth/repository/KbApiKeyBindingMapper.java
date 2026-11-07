package com.aiworker.kbopen.auth.repository;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import com.aiworker.kbopen.auth.model.KbApiKeyBindingEntity;

@Mapper
public interface KbApiKeyBindingMapper extends BaseMapper<KbApiKeyBindingEntity> {
}
