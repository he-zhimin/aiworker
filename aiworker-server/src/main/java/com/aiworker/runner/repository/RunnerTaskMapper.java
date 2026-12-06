package com.aiworker.runner.repository;

import com.aiworker.runner.model.RunnerTaskEntity;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.time.Instant;

@Mapper
public interface RunnerTaskMapper extends BaseMapper<RunnerTaskEntity> {

    @Select("SELECT * FROM aiworker_runner_task WHERE workspace_id=#{workspaceId} AND status='queued' "
            + "ORDER BY create_time ASC, id ASC LIMIT 1")
    RunnerTaskEntity selectNextQueued(@Param("workspaceId") Long workspaceId);

    @Update("UPDATE aiworker_runner_task SET status='claimed', runner_id=#{runnerId}, lease_id=#{leaseId}, "
            + "lease_expires_at=#{expiresAt}, attempts=attempts+1, claimed_at=#{now}, started_at=#{now}, "
            + "update_time=#{now} WHERE id=#{taskId} AND status='queued'")
    int claim(@Param("taskId") Long taskId, @Param("runnerId") Long runnerId,
              @Param("leaseId") String leaseId, @Param("now") Instant now,
              @Param("expiresAt") Instant expiresAt);

    @Update("UPDATE aiworker_runner_task SET lease_expires_at=#{expiresAt}, update_time=#{now} "
            + "WHERE id=#{taskId} AND runner_id=#{runnerId} AND lease_id=#{leaseId} "
            + "AND status IN ('claimed','running')")
    int extendLease(@Param("taskId") Long taskId, @Param("runnerId") Long runnerId,
                    @Param("leaseId") String leaseId, @Param("now") Instant now,
                    @Param("expiresAt") Instant expiresAt);

    @Update("UPDATE aiworker_runner_task SET status=#{status}, exit_code=#{exitCode}, "
            + "output_ref=#{outputRef}, error_message=#{errorMessage}, finished_at=#{now}, update_time=#{now} "
            + "WHERE id=#{taskId} AND runner_id=#{runnerId} AND lease_id=#{leaseId} "
            + "AND status IN ('claimed','running')")
    int completeFenced(@Param("taskId") Long taskId, @Param("runnerId") Long runnerId,
                       @Param("leaseId") String leaseId, @Param("status") String status,
                       @Param("exitCode") Integer exitCode, @Param("outputRef") String outputRef,
                       @Param("errorMessage") String errorMessage, @Param("now") Instant now);

    @Update("UPDATE aiworker_runner_task SET status='timed_out', "
            + "error_message='runner lease expired after max attempts', finished_at=#{now}, update_time=#{now} "
            + "WHERE status IN ('claimed','running') AND lease_expires_at IS NOT NULL "
            + "AND lease_expires_at <= #{now} AND attempts >= max_attempts")
    int timeOutExpired(@Param("now") Instant now);

    @Update("UPDATE aiworker_runner_task SET status='queued', runner_id=NULL, lease_id=NULL, "
            + "lease_expires_at=NULL, claimed_at=NULL, started_at=NULL, update_time=#{now} "
            + "WHERE status IN ('claimed','running') AND lease_expires_at IS NOT NULL "
            + "AND lease_expires_at <= #{now} AND attempts < max_attempts")
    int requeueExpired(@Param("now") Instant now);

    @Update("UPDATE aiworker_runner_task SET status='cancelled', error_message=#{reason}, "
            + "finished_at=#{now}, update_time=#{now} WHERE run_id=#{runId} AND status='queued'")
    int cancelQueuedForRun(@Param("runId") Long runId, @Param("reason") String reason,
                           @Param("now") Instant now);

    @Update("UPDATE aiworker_runner_task SET cancel_requested=1, update_time=#{now} "
            + "WHERE run_id=#{runId} AND status IN ('claimed','running')")
    int requestCancelForRun(@Param("runId") Long runId, @Param("now") Instant now);

    @Update("UPDATE aiworker_runner_task SET status='cancelled', error_message=#{reason}, "
            + "finished_at=#{now}, update_time=#{now} WHERE id=#{taskId} AND status='queued'")
    int cancelQueued(@Param("taskId") Long taskId, @Param("reason") String reason,
                     @Param("now") Instant now);

    @Update("UPDATE aiworker_runner_task SET cancel_requested=1, update_time=#{now} "
            + "WHERE id=#{taskId} AND status IN ('claimed','running')")
    int requestCancel(@Param("taskId") Long taskId, @Param("now") Instant now);
}
