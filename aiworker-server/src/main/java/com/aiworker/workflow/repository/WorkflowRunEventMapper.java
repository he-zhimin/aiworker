package com.aiworker.workflow.repository;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.aiworker.workflow.model.WorkflowRunEventEntity;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.time.Instant;

@Mapper
public interface WorkflowRunEventMapper extends BaseMapper<WorkflowRunEventEntity> {

    @Select("SELECT * FROM aiworker_workflow_run_event WHERE event_id=#{eventId}")
    WorkflowRunEventEntity selectByEventId(@Param("eventId") String eventId);

    @Update("UPDATE aiworker_workflow_run SET event_seq=event_seq+1 WHERE id=#{runId} AND workspace_id=#{workspaceId}")
    int incrementEventSeqForUpdate(@Param("runId") Long runId, @Param("workspaceId") Long workspaceId);

    @Update("UPDATE aiworker_workflow_run SET event_seq=event_seq+1 WHERE id=#{runId} AND workspace_id=#{workspaceId} AND lease_owner=#{owner} AND lease_generation=#{generation} AND state='running' AND lease_expires_at > #{now}")
    int incrementEventSeqForLease(@Param("runId") Long runId, @Param("workspaceId") Long workspaceId,
                                  @Param("owner") String owner, @Param("generation") long generation,
                                  @Param("now") Instant now);
}
