package com.aiworker.skill.routine.repository;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import com.aiworker.skill.routine.model.SkillRoutineCandidateEntity;

/**
 * Data access for recurring-request candidates.
 *
 * @author aiworker Team
 */
@Mapper
public interface SkillRoutineCandidateMapper extends BaseMapper<SkillRoutineCandidateEntity> {
}
