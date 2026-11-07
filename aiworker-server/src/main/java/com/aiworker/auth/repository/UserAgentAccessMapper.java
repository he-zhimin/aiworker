package com.aiworker.auth.repository;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import com.aiworker.auth.model.UserAgentAccessEntity;

@Mapper
public interface UserAgentAccessMapper extends BaseMapper<UserAgentAccessEntity> {
}