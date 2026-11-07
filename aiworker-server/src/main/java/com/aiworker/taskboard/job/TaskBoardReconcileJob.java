package com.aiworker.taskboard.job;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import com.aiworker.taskboard.source.TeamTaskSourceAdapter;

/**
 * Periodic repair sweep for the board projection.
 *
 * <p>The projection is written through at state transitions, but write-through
 * points can be missed (a crashed run, a source that changes without passing
 * through the patched method, a deploy mid-flight). This sweep re-derives every
 * row from the sources, which is why the projection table can be dropped and
 * rebuilt at any time without data loss.
 *
 * <p>Add further source adapters here as stages 7/8 land.
 *
 * @author aiworker Team
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class TaskBoardReconcileJob {

    private final TeamTaskSourceAdapter teamTaskSource;

    /**
     * Every 5 minutes by default; override with
     * {@code aiworker.task-board.reconcile-interval-ms}.
     */
    @Scheduled(fixedDelayString = "${aiworker.task-board.reconcile-interval-ms:300000}",
            initialDelay = 30_000)
    public void sweep() {
        try {
            int rows = teamTaskSource.reconcile();
            log.debug("[task-board] reconcile sweep completed, {} rows", rows);
        } catch (Exception e) {
            // Never let a derived-view repair job take down the scheduler thread.
            log.warn("[task-board] reconcile sweep failed: {}", e.getMessage());
        }
    }
}
