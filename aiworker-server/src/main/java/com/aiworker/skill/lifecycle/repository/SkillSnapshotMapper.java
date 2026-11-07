package com.aiworker.skill.lifecycle.repository;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import com.aiworker.skill.lifecycle.model.SkillSnapshotEntity;

/**
 * Data access for skill library restore points.
 *
 * @author aiworker Team
 */
@Mapper
public interface SkillSnapshotMapper extends BaseMapper<SkillSnapshotEntity> {
}
