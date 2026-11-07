package com.aiworker.wiki.repository;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import com.aiworker.wiki.model.WikiPageTypeProfileEntity;

/**
 * Mapper for {@link WikiPageTypeProfileEntity}.
 *
 * @author aiworker Team
 */
@Mapper
public interface WikiPageTypeProfileMapper extends BaseMapper<WikiPageTypeProfileEntity> {
}
