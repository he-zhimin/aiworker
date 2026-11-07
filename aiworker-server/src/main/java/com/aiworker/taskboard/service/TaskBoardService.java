package com.aiworker.taskboard.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import com.aiworker.taskboard.model.TaskBoardItemEntity;
import com.aiworker.taskboard.model.TaskBoardQuery;
import com.aiworker.taskboard.model.TaskBoardSource;
import com.aiworker.taskboard.model.TaskBoardStatus;
import com.aiworker.taskboard.repository.TaskBoardItemMapper;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Query surface for the unified task board.
 *
 * <p>Everything here is a read against the projection table; writes go through
 * {@link TaskBoardProjection} so the two responsibilities stay separable and
 * the projection can be rebuilt independently.
 *
 * @author aiworker Team
 */
@Service
@RequiredArgsConstructor
public class TaskBoardService {

    private final TaskBoardItemMapper mapper;

    /**
     * Filtered, newest-first listing. Every dimension is optional; an empty
     * query yields the most recent work in the workspace.
     */
    public List<TaskBoardItemEntity> list(TaskBoardQuery query) {
        return mapper.selectList(buildWrapper(query));
    }

    /**
     * Counts by unified status and by source, used by the board's summary strip.
     * Uses the same filters as {@link #list(TaskBoardQuery)} minus pagination so
     * the numbers always match what the list can return.
     */
    public Map<String, Object> stats(TaskBoardQuery query) {
        LambdaQueryWrapper<TaskBoardItemEntity> wrapper = buildWrapper(query);
        List<TaskBoardItemEntity> rows = mapper.selectList(wrapper);

        Map<String, Long> byStatus = new LinkedHashMap<>();
        Map<String, Long> bySource = new LinkedHashMap<>();
        for (String s : TaskBoardStatus.TERMINAL) {
            byStatus.put(s, 0L);
        }
        byStatus.putIfAbsent(TaskBoardStatus.QUEUED, 0L);
        byStatus.putIfAbsent(TaskBoardStatus.RUNNING, 0L);
        byStatus.putIfAbsent(TaskBoardStatus.WAITING_HUMAN, 0L);
        for (String s : TaskBoardSource.ALL) {
            bySource.put(s, 0L);
        }

        long actionable = 0L;
        long failed = 0L;
        for (TaskBoardItemEntity row : rows) {
            String status = row.getStatus() == null ? TaskBoardStatus.QUEUED : row.getStatus();
            byStatus.merge(status, 1L, Long::sum);
            bySource.merge(row.getSourceType(), 1L, Long::sum);
            if (TaskBoardStatus.WAITING_HUMAN.equals(status)) {
                actionable++;
            }
            if (row.getFailureCount() != null && row.getFailureCount() > 0) {
                failed++;
            }
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("total", (long) rows.size());
        out.put("byStatus", byStatus);
        out.put("bySource", bySource);
        out.put("actionable", actionable);
        out.put("withFailures", failed);
        return out;
    }

    /** Single projection row, used by the detail drawer. */
    public TaskBoardItemEntity get(String sourceType, String sourceId) {
        return mapper.selectOne(new LambdaQueryWrapper<TaskBoardItemEntity>()
                .eq(TaskBoardItemEntity::getSourceType, sourceType)
                .eq(TaskBoardItemEntity::getSourceId, sourceId)
                .last("LIMIT 1"));
    }

    private LambdaQueryWrapper<TaskBoardItemEntity> buildWrapper(TaskBoardQuery query) {
        LambdaQueryWrapper<TaskBoardItemEntity> w = new LambdaQueryWrapper<>();
        w.eq(TaskBoardItemEntity::getWorkspaceId, query.getWorkspaceId());

        if (query.getSourceTypes() != null && query.getSourceTypes().length > 0) {
            w.in(TaskBoardItemEntity::getSourceType, (Object[]) query.getSourceTypes());
        }
        if (query.getStatuses() != null && query.getStatuses().length > 0) {
            w.in(TaskBoardItemEntity::getStatus, (Object[]) query.getStatuses());
        }
        if (query.getAgentId() != null) {
            w.eq(TaskBoardItemEntity::getAgentId, query.getAgentId());
        } else if (query.getAgentIds() != null) {
            if (query.getAgentIds().isEmpty()) {
                // 没有可见员工：用恒假条件避免空集合被 MyBatis-Plus 忽略后全量返回。
                w.eq(TaskBoardItemEntity::getId, -1L);
            } else {
                w.in(TaskBoardItemEntity::getAgentId, query.getAgentIds());
            }
        }
        if (query.getTeamId() != null) {
            w.eq(TaskBoardItemEntity::getTeamId, query.getTeamId());
        }
        if (query.getFrom() != null) {
            w.ge(TaskBoardItemEntity::getSortTime, query.getFrom());
        }
        if (query.getTo() != null) {
            w.le(TaskBoardItemEntity::getSortTime, query.getTo());
        }

        w.orderByDesc(TaskBoardItemEntity::getSortTime);

        int limit = query.getLimit() == null || query.getLimit() <= 0 ? 50 : Math.min(query.getLimit(), 500);
        int offset = query.getOffset() == null || query.getOffset() < 0 ? 0 : query.getOffset();
        w.last("LIMIT " + limit + " OFFSET " + offset);
        return w;
    }
}
