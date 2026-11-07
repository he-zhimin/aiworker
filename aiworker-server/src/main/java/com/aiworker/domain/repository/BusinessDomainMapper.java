package com.aiworker.domain.repository;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import com.aiworker.domain.model.BusinessDomainEntity;

@Mapper
public interface BusinessDomainMapper extends BaseMapper<BusinessDomainEntity> {
}