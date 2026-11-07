package com.aiworker.taskboard.model;

/**
 * Unified board state machine shared by all four work sources.
 *
 * <p>Every source has its own native status; the board normalises them into
 * this set so one filter works across everything. The native status is always
 * preserved in {@code metadata.originalStatus} for drill-down.
 *
 * <pre>
 *   queued ──▶ running ──▶ waiting_human ──▶ completed
 *                 │            (approval          │
 *                 │           | expert            │
 *                 │           | input)            │
 *                 └──────────────┬────────────────┤
 *                                ▼                ▼
 *                             failed      completed_with_failures
 *                                ▲
 *                          cancelled
 * </pre>
 *
 * <p>These are plain constants rather than an enum because values are stored
 * as free-form VARCHAR and compared against source-side strings; keeping them
 * as constants avoids a parse step on every projection write.
 *
 * @author aiworker Team
 */
public final class TaskBoardStatus {

    private TaskBoardStatus() {
    }

    /** Accepted but not started. */
    public static final String QUEUED = "queued";

    /** An agent / workflow is actively working on it. */
    public static final String RUNNING = "running";

    /** Parked on a human: approval, expert answer, or missing input. */
    public static final String WAITING_HUMAN = "waiting_human";

    /** Finished successfully. */
    public static final String COMPLETED = "completed";

    /** The run ended, but at least one node / step failed. */
    public static final String COMPLETED_WITH_FAILURES = "completed_with_failures";

    /** Terminated by failure. */
    public static final String FAILED = "failed";

    /** Cancelled by a human or a superseding run. */
    public static final String CANCELLED = "cancelled";

    /** Values a human still has to act on — drives the "needs you" filter. */
    public static final String[] ACTIONABLE = {WAITING_HUMAN};

    /** Terminal values — excluded from the "live" filter. */
    public static final String[] TERMINAL = {
            COMPLETED, COMPLETED_WITH_FAILURES, FAILED, CANCELLED
    };
}
