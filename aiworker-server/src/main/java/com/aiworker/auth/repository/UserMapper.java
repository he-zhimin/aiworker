package com.aiworker.auth.repository;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import com.aiworker.auth.model.UserEntity;

/**
 * 用户 Mapper
 *
 * @author aiworker Team
 */
@Mapper
public interface UserMapper extends BaseMapper<UserEntity> {
}
