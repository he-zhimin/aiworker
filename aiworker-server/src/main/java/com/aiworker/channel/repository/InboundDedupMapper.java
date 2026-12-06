package com.aiworker.channel.repository;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import com.aiworker.channel.model.InboundDedupEntry;

/**
 * 入站去重认领表 Mapper。对应 V194 的 {@code aiworker_inbound_dedup}。
 */
@Mapper
public interface InboundDedupMapper extends BaseMapper<InboundDedupEntry> {
}