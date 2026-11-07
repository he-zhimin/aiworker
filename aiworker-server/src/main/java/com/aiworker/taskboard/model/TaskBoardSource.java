package com.aiworker.taskboard.model;

/**
 * The four work sources aggregated onto the unified board.
 *
 * @author aiworker Team
 */
public final class TaskBoardSource {

    private TaskBoardSource() {
    }

    /** {@code aiworker_team_task} — work dispatched across an agent team. */
    public static final String TEAM_TASK = "team_task";

    /** A live chat-driven run (driven from {@code RunningConversationRegistry}). */
    public static final String CONVERSATION = "conversation";

    /** {@code aiworker_workflow_execution} — a workflow run. */
    public static final String WORKFLOW_RUN = "workflow_run";

    /** A trigger firing (cron / webhook / event / channel message / ...). */
    public static final String TRIGGER_RUN = "trigger_run";

    public static final String[] ALL = {TEAM_TASK, CONVERSATION, WORKFLOW_RUN, TRIGGER_RUN};
}
