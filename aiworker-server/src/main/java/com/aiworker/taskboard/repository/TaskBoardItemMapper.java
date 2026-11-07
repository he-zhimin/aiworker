package com.aiworker.taskboard.repository;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import com.aiworker.taskboard.model.TaskBoardItemEntity;

/**
 * Mapper for the unified task board projection.
 *
 * @author aiworker Team
 */
@Mapper
public interface TaskBoardItemMapper extends BaseMapper<TaskBoardItemEntity> {
}
