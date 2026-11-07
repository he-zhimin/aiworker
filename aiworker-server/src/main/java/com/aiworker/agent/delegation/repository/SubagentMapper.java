package com.aiworker.agent.delegation.repository;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import com.aiworker.agent.delegation.SubagentEntity;

/**
 * MyBatis Plus mapper for {@link SubagentEntity}.
 *
 * <p>Lives under a {@code repository} sub-package per project convention —
 * {@code aiworkerApplication} uses {@code @MapperScan("com.aiworker.**.repository")}.
 * Putting the mapper elsewhere makes startup fail with a missing-bean error.
 */
@Mapper
public interface SubagentMapper extends BaseMapper<SubagentEntity> {
}