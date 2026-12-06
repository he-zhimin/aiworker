package com.aiworker.workflow.repository;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;
import com.aiworker.workflow.model.WorkflowRunPauseEntity;

@Mapper
public interface WorkflowRunPauseMapper extends BaseMapper<WorkflowRunPauseEntity> {

    @Select("SELECT * FROM aiworker_workflow_run_pause WHERE pause_token=#{pauseToken} AND resumed_at IS NULL FOR UPDATE")
    WorkflowRunPauseEntity selectOpenByTokenForUpdate(@Param("pauseToken") String pauseToken);

    @Update("UPDATE aiworker_workflow_run_pause SET step_id=#{stepId} WHERE run_id=#{runId} AND step_id=#{oldStepId} AND resumed_at IS NULL")
    int rebindStep(@Param("runId") Long runId, @Param("oldStepId") Long oldStepId,
                   @Param("stepId") Long stepId);

    @Update("UPDATE aiworker_workflow_run_pause SET attempt_no=#{attemptNo}, rework_no=#{reworkNo} WHERE run_id=#{runId} AND step_id=#{stepId} AND pause_token=#{pauseToken} AND resumed_at IS NULL")
    int attachAttempt(@Param("runId") Long runId, @Param("stepId") Long stepId,
                      @Param("pauseToken") String pauseToken, @Param("attemptNo") int attemptNo,
                      @Param("reworkNo") int reworkNo);
}
