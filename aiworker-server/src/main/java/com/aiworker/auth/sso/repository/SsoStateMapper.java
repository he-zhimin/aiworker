package com.aiworker.auth.sso.repository;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import com.aiworker.auth.sso.model.SsoStateEntity;

/**
 * OAuth2 state / bind-token 存储 Mapper。
 *
 * @author aiworker Team
 */
@Mapper
public interface SsoStateMapper extends BaseMapper<SsoStateEntity> {
}
