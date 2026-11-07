package com.aiworker.agent.delegation;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Component;
import com.aiworker.agent.delegation.repository.SubagentMapper;

import java.time.LocalDateTime;

/**
 * Off-hot-path persistence for the sub-agent delegation registry.
 *
 * <p>Listens to {@link SubagentStartedEvent} / {@link SubagentTerminatedEvent}
 * emitted by {@link SubagentRegistry} and mirrors each sub-agent lifecycle onto
 * {@code aiworker_subagent}. Writes are {@code @Async}: the registry mutates the
 * in-memory map synchronously (operator API / heartbeat keep working), the DB is
 * eventually consistent. This mirrors {@code AuditEventService#insertAsync}.
 *
 * <p>Reads are lossy-tolerant by design — a failure here must never affect the
 * delegation itself, hence the try/catch + warn on every entry point.
 *
 * <p>Upsert keyed on {@code subagent_id}: a {@link SubagentTerminatedEvent} that
 * arrives before its {@link SubagentStartedEvent} (possible after a restart
 * replay) creates the row instead of failing.
 *
 * @author aiworker Team
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class SubagentPersistenceListener {

    private final SubagentMapper subagentMapper;

    /** Persist a freshly-spawned sub-agent. */
    @Async
    @EventListener
    public void onStarted(SubagentStartedEvent event) {
        try {
            SubagentRegistry.SubagentRecord r = event.record();
            SubagentEntity e = toEntity(r);
            upsert(e);
        } catch (Exception ex) {
            log.warn("Failed to persist subagent start: {}", ex.getMessage());
        }
    }

    /** Mark a sub-agent record terminal (status / ended_at / result). */
    @Async
    @EventListener
    public void onTerminated(SubagentTerminatedEvent event) {
        try {
            SubagentEntity e = new SubagentEntity();
            e.setSubagentId(event.subagentId());
            e.setStatus(event.status());
            e.setEndedAt(LocalDateTime.now());
            e.setResult(truncate(event.result(), 4000));
            e.setUpdateTime(LocalDateTime.now());
            upsert(e);
        } catch (Exception ex) {
            log.warn("Failed to persist subagent termination {}: {}", event.subagentId(), ex.getMessage());
        }
    }

    /** Insert-if-absent else update-on-matching-subagent-id. */
    private void upsert(SubagentEntity e) {
        SubagentEntity existing = subagentMapper.selectOne(
                new LambdaQueryWrapper<SubagentEntity>()
                        .eq(SubagentEntity::getSubagentId, e.getSubagentId())
                        .last("LIMIT 1"));
        if (existing == null) {
            if (e.getCreateTime() == null) e.setCreateTime(LocalDateTime.now());
            if (e.getUpdateTime() == null) e.setUpdateTime(LocalDateTime.now());
            subagentMapper.insert(e);
        } else {
            e.setId(existing.getId());
            if (e.getCreateTime() == null) e.setCreateTime(existing.getCreateTime());
            if (e.getUpdateTime() == null) e.setUpdateTime(LocalDateTime.now());
            subagentMapper.updateById(e);
        }
    }

    private SubagentEntity toEntity(SubagentRegistry.SubagentRecord r) {
        SubagentEntity e = new SubagentEntity();
        e.setSubagentId(r.subagentId());
        e.setParentConversationId(r.parentConversationId());
        e.setChildConversationId(r.childConversationId());
        e.setParentSubagentId(r.parentSubagentId());
        e.setAgentId(r.agentId());
        e.setGoal(truncate(r.goal(), 1024));
        e.setStatus(r.status().get());
        e.setDepth(r.depth());
        e.setRootConversationId(r.rootConversationId());
        e.setToolCount(r.toolCount().get());
        e.setLastTool(truncate(r.lastTool().get(), 255));
        e.setCurrentPhase(truncate(r.currentPhase().get(), 64));
        e.setStartedAt(LocalDateTime.ofInstant(
                java.time.Instant.ofEpochMilli(r.startedAt()),
                java.time.ZoneId.systemDefault()));
        return e;
    }

    private String truncate(String s, int max) {
        if (s == null) return null;
        return s.length() > max ? s.substring(0, max) : s;
    }
}