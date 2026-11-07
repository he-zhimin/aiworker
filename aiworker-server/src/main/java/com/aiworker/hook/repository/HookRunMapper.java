package com.aiworker.hook.repository;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import com.aiworker.hook.model.HookRunEntity;

@Mapper
public interface HookRunMapper extends BaseMapper<HookRunEntity> {
}
