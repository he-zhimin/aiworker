package com.aiworker.workflow.repository;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.aiworker.workflow.model.WorkflowDagAttemptEntity;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;

import java.time.Instant;

@Mapper
public interface WorkflowDagAttemptMapper extends BaseMapper<WorkflowDagAttemptEntity> {

    @Update("UPDATE aiworker_workflow_dag_attempt SET state=#{state}, output_ref=#{outputRef}, error_message=#{errorMessage}, completed_at=#{completedAt} WHERE id=#{id} AND run_id=#{runId} AND workspace_id=#{workspaceId} AND generation=#{generation} AND state='dispatched'")
    int completeFenced(@Param("id") Long id, @Param("runId") Long runId,
                       @Param("workspaceId") Long workspaceId, @Param("generation") long generation,
                       @Param("state") String state, @Param("outputRef") String outputRef,
                       @Param("errorMessage") String errorMessage, @Param("completedAt") Instant completedAt);

    @Update("UPDATE aiworker_workflow_dag_attempt SET state=#{state}, output_ref=#{outputRef}, error_message=#{errorMessage}, completed_at=#{completedAt} WHERE id=#{id} AND run_id=#{runId} AND generation=#{generation} AND state='paused'")
    int resolvePaused(@Param("id") Long id, @Param("runId") Long runId,
                      @Param("generation") long generation, @Param("state") String state,
                      @Param("outputRef") String outputRef, @Param("errorMessage") String errorMessage,
                      @Param("completedAt") Instant completedAt);

    @Update("UPDATE aiworker_workflow_dag_attempt SET state='needs_manual_review', error_message=#{errorMessage}, completed_at=#{completedAt} WHERE run_id=#{runId} AND workspace_id=#{workspaceId} AND state IN ('dispatched','running','paused')")
    int markUnconfirmedForReview(@Param("runId") Long runId, @Param("workspaceId") Long workspaceId,
                                 @Param("errorMessage") String errorMessage, @Param("completedAt") Instant completedAt);
}
