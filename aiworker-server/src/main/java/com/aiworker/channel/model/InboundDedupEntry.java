package com.aiworker.channel.model;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 入站消息去重的持久化认领行（V194）。
 *
 * <p>仅当 {@code aiworker.channel.dedup.store=db}（或渠道为 webhook 接入模式，
 * 由 {@code ChannelMessageRouter} 强制）时使用；默认仍是进程内实现。
 * 多实例部署下同一事件可能被投递到不同节点，只有共享存储才能保证「只处理一次」。
 *
 * <p>主键是 {@code channelId:identity}（见
 * {@code InboundMessageDeduplicator#key}），TTL 由 {@code claimed_at} 判定，
 * 过期行由定时任务清理。过期重投用条件 UPDATE 抢占，两个节点只有一个能更新成功。
 */
@Data
@TableName("aiworker_inbound_dedup")
public class InboundDedupEntry {

    /** {@code channelId:identity}，与应用层 key 完全一致。 */
    @TableId(type = IdType.INPUT)
    private String dedupKey;

    private LocalDateTime claimedAt;
}