package com.aiworker.workflow.repository;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;
import com.aiworker.workflow.model.WorkflowRunEntity;

import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;

@Mapper
public interface WorkflowRunMapper extends BaseMapper<WorkflowRunEntity> {

    @Select("SELECT * FROM aiworker_workflow_run WHERE id=#{runId} AND workspace_id=#{workspaceId} FOR UPDATE")
    WorkflowRunEntity selectForUpdate(@Param("runId") Long runId, @Param("workspaceId") Long workspaceId);

    @Update("UPDATE aiworker_workflow_run SET lease_expires_at=#{expiresAt} WHERE id=#{runId} AND workspace_id=#{workspaceId} AND lease_owner=#{owner} AND lease_generation=#{generation} AND state='running' AND lease_expires_at > #{now}")
    int renewLease(@Param("runId") Long runId, @Param("workspaceId") Long workspaceId,
                   @Param("owner") String owner, @Param("generation") long generation,
                   @Param("now") Instant now, @Param("expiresAt") Instant expiresAt);

    @Update("UPDATE aiworker_workflow_run SET lease_owner=#{newOwner}, lease_expires_at=#{expiresAt}, lease_generation=lease_generation+1 WHERE id=#{runId} AND workspace_id=#{workspaceId} AND lease_generation=#{expectedGeneration} AND state='running' AND (lease_expires_at IS NULL OR lease_expires_at <= #{now})")
    int claimExpiredLease(@Param("runId") Long runId, @Param("workspaceId") Long workspaceId,
                          @Param("newOwner") String newOwner, @Param("expectedGeneration") long expectedGeneration,
                          @Param("now") Instant now, @Param("expiresAt") Instant expiresAt);

    @Update("UPDATE aiworker_workflow_run SET lease_owner=NULL, lease_expires_at=NULL WHERE id=#{runId} AND workspace_id=#{workspaceId} AND lease_owner=#{owner} AND lease_generation=#{generation} AND state='running'")
    int releaseLease(@Param("runId") Long runId, @Param("workspaceId") Long workspaceId,
                     @Param("owner") String owner, @Param("generation") long generation);

    @Select("SELECT * FROM aiworker_workflow_run WHERE runtime_version='dag-v2' AND state='running' AND lease_expires_at IS NOT NULL AND lease_expires_at <= #{now} ORDER BY id LIMIT #{limit}")
    List<WorkflowRunEntity> selectExpiredRunning(@Param("now") Instant now, @Param("limit") int limit);

    @Update("UPDATE aiworker_workflow_run SET state=#{state}, final_output_ref=#{finalOutputRef}, error_message=#{errorMessage}, completed_at=#{completedAt}, lease_owner=NULL, lease_expires_at=NULL WHERE id=#{runId} AND workspace_id=#{workspaceId} AND lease_owner=#{owner} AND lease_generation=#{generation} AND state='running' AND lease_expires_at > #{now}")
    int finish(@Param("runId") Long runId, @Param("workspaceId") Long workspaceId,
               @Param("owner") String owner, @Param("generation") long generation,
               @Param("now") Instant now, @Param("state") String state,
               @Param("finalOutputRef") String finalOutputRef, @Param("errorMessage") String errorMessage,
               @Param("completedAt") LocalDateTime completedAt);

    @Update("UPDATE aiworker_workflow_run SET state='paused', lease_owner=NULL, lease_expires_at=NULL WHERE id=#{runId} AND workspace_id=#{workspaceId} AND lease_owner=#{owner} AND lease_generation=#{generation} AND state='running' AND lease_expires_at > #{now}")
    int pause(@Param("runId") Long runId, @Param("workspaceId") Long workspaceId,
              @Param("owner") String owner, @Param("generation") long generation, @Param("now") Instant now);

    @Update("UPDATE aiworker_workflow_run SET state='running', current_rework_no=#{reworkNo}, lease_owner=#{owner}, lease_expires_at=#{expiresAt}, lease_generation=lease_generation+1 WHERE id=#{runId} AND workspace_id=#{workspaceId} AND lease_generation=#{generation} AND state='paused'")
    int resumePaused(@Param("runId") Long runId, @Param("workspaceId") Long workspaceId,
                     @Param("generation") long generation, @Param("reworkNo") int reworkNo,
                     @Param("owner") String owner, @Param("expiresAt") Instant expiresAt);

    @Update("UPDATE aiworker_workflow_run SET current_rework_no=#{reworkNo} WHERE id=#{runId} AND workspace_id=#{workspaceId} AND lease_owner=#{owner} AND lease_generation=#{generation} AND state='running' AND lease_expires_at > #{now}")
    int advanceRework(@Param("runId") Long runId, @Param("workspaceId") Long workspaceId,
                      @Param("owner") String owner, @Param("generation") long generation,
                      @Param("reworkNo") int reworkNo, @Param("now") Instant now);

    @Update("UPDATE aiworker_workflow_run SET cancel_requested_at=#{now} WHERE id=#{runId} AND workspace_id=#{workspaceId} AND state='running' AND cancel_requested_at IS NULL")
    int requestCancel(@Param("runId") Long runId, @Param("workspaceId") Long workspaceId,
                      @Param("now") Instant now);

    @Update("UPDATE aiworker_workflow_run SET state='cancelled', error_message=#{reason}, completed_at=#{completedAt}, lease_owner=NULL, lease_expires_at=NULL WHERE id=#{runId} AND workspace_id=#{workspaceId} AND state IN ('pending','paused')")
    int cancelPendingOrPaused(@Param("runId") Long runId, @Param("workspaceId") Long workspaceId,
                              @Param("reason") String reason, @Param("completedAt") LocalDateTime completedAt);

    @Update("UPDATE aiworker_workflow_run SET state='failed', error_message=#{errorMessage}, completed_at=#{completedAt}, lease_owner=NULL, lease_expires_at=NULL WHERE id=#{runId} AND workspace_id=#{workspaceId} AND lease_generation=#{generation} AND state='paused'")
    int finishPaused(@Param("runId") Long runId, @Param("workspaceId") Long workspaceId,
                     @Param("generation") long generation, @Param("errorMessage") String errorMessage,
                     @Param("completedAt") LocalDateTime completedAt);
}
