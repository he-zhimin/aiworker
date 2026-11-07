package com.aiworker.task.repository;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import com.aiworker.task.model.AsyncTaskEntity;

/**
 * 异步任务 Mapper
 *
 * @author aiworker Team
 */
@Mapper
public interface AsyncTaskMapper extends BaseMapper<AsyncTaskEntity> {
}
