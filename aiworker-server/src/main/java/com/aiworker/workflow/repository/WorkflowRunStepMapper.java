package com.aiworker.workflow.repository;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;
import com.aiworker.workflow.model.WorkflowRunStepEntity;

import java.time.LocalDateTime;

@Mapper
public interface WorkflowRunStepMapper extends BaseMapper<WorkflowRunStepEntity> {

    @Update("UPDATE aiworker_workflow_run_step SET state=#{state}, output_ref=#{outputRef}, output_summary=#{summary}, output_content_type=#{contentType}, error_message=#{errorMessage}, duration_ms=#{durationMs}, token_input=#{tokenInput}, token_output=#{tokenOutput}, completed_at=#{completedAt}, routes_json=#{routesJson} WHERE id=#{stepId} AND run_id=#{runId} AND generation=#{generation}")
    int completeFenced(@Param("stepId") Long stepId, @Param("runId") Long runId,
                       @Param("generation") long generation, @Param("state") String state,
                       @Param("outputRef") String outputRef, @Param("summary") String summary,
                       @Param("contentType") String contentType, @Param("errorMessage") String errorMessage,
                       @Param("durationMs") Long durationMs, @Param("tokenInput") Long tokenInput,
                       @Param("tokenOutput") Long tokenOutput, @Param("completedAt") LocalDateTime completedAt,
                       @Param("routesJson") String routesJson);
}
