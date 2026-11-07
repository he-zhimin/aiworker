package com.aiworker.system.featureflag.repository;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import com.aiworker.system.featureflag.FeatureFlagEntity;

/**
 * MyBatis Plus mapper for {@link FeatureFlagEntity}.
 *
 * <p>Mapper interface lives under a {@code repository} sub-package as required
 * by the application-wide {@code @MapperScan("com.aiworker.**.repository")}.
 *
 * @author aiworker Team
 */
@Mapper
public interface FeatureFlagMapper extends BaseMapper<FeatureFlagEntity> {
}
