package com.aiworker.taskboard.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import com.aiworker.taskboard.model.TaskBoardItemEntity;
import com.aiworker.taskboard.model.TaskBoardStatus;
import com.aiworker.taskboard.repository.TaskBoardItemMapper;

import java.time.LocalDateTime;
import java.util.function.Consumer;

/**
 * Write-through entry point for the board projection.
 *
 * <p>Source adapters call {@link #upsert(String, String, Consumer)} at every
 * meaningful state transition. The patch consumer receives either the existing
 * row or a freshly initialised one, so callers never have to know whether a
 * projection already exists — they just set the fields they know about.
 *
 * <p>Only fields the caller sets are written; {@code normalize} fills defaults
 * for anything left unset. A missing projection is never fatal: the
 * reconciliation job repairs it on its next sweep.
 *
 * @author aiworker Team
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class TaskBoardProjection {

    private final TaskBoardItemMapper mapper;

    /**
     * Create or update the projection row for {@code (sourceType, sourceId)}.
     *
     * @param sourceType one of {@link com.aiworker.taskboard.model.TaskBoardSource}
     * @param sourceId   id of the record in the source table, as a string
     * @param patch      mutator applied to the existing or new row
     */
    public void upsert(String sourceType, String sourceId, Consumer<TaskBoardItemEntity> patch) {
        if (sourceType == null || sourceId == null) {
            return;
        }
        try {
            TaskBoardItemEntity row = findOrInit(sourceType, sourceId);
            patch.accept(row);
            normalize(row);
            if (row.getId() == null) {
                mapper.insert(row);
            } else {
                mapper.updateById(row);
            }
        } catch (Exception e) {
            // The board is a derived view — a projection failure must never
            // break the primary flow that triggered it.
            log.warn("[task-board] upsert failed source={} id={}: {}",
                    sourceType, sourceId, e.getMessage());
        }
    }

    /** Drop the projection (used when a transient source, e.g. a chat run, ends). */
    public void remove(String sourceType, String sourceId) {
        if (sourceType == null || sourceId == null) {
            return;
        }
        try {
            mapper.delete(new LambdaQueryWrapper<TaskBoardItemEntity>()
                    .eq(TaskBoardItemEntity::getSourceType, sourceType)
                    .eq(TaskBoardItemEntity::getSourceId, sourceId));
        } catch (Exception e) {
            log.warn("[task-board] remove failed source={} id={}: {}",
                    sourceType, sourceId, e.getMessage());
        }
    }

    private TaskBoardItemEntity findOrInit(String sourceType, String sourceId) {
        TaskBoardItemEntity existing = mapper.selectOne(new LambdaQueryWrapper<TaskBoardItemEntity>()
                .eq(TaskBoardItemEntity::getSourceType, sourceType)
                .eq(TaskBoardItemEntity::getSourceId, sourceId)
                .last("LIMIT 1"));
        if (existing != null) {
            return existing;
        }
        TaskBoardItemEntity row = new TaskBoardItemEntity();
        row.setSourceType(sourceType);
        row.setSourceId(sourceId);
        row.setDeleted(0);
        return row;
    }

    private void normalize(TaskBoardItemEntity row) {
        LocalDateTime now = LocalDateTime.now();
        if (row.getStatus() == null) {
            row.setStatus(TaskBoardStatus.QUEUED);
        }
        if (row.getFailureCount() == null) {
            row.setFailureCount(0);
        }
        if (row.getDeleted() == null) {
            row.setDeleted(0);
        }
        if (row.getSortTime() == null) {
            row.setSortTime(now);
        }
        if (!TaskBoardStatus.WAITING_HUMAN.equals(row.getStatus())) {
            row.setWaitingReason(null);
        }
    }
}
