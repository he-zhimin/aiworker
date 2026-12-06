-- Rollback only if Flyway has NOT yet migrated the recovered copy beyond V185.
-- Once newer migrations run, restore the pre-recovery file backup instead.
SELECT 1 / CASE
  WHEN EXISTS (SELECT 1 FROM INFORMATION_SCHEMA.TABLES WHERE TABLE_NAME = 'aiworker_agent')
   AND EXISTS (SELECT 1 FROM INFORMATION_SCHEMA.TABLES WHERE TABLE_NAME = 'aiworker_workspace')
   AND NOT EXISTS (SELECT 1 FROM flyway_schema_history WHERE CAST(version AS INT) > 185)
  THEN 1 ELSE 0 END AS rollback_guard;

ALTER TABLE aiworker_acp_endpoint RENAME TO mate_acp_endpoint;
ALTER TABLE aiworker_agent RENAME TO mate_agent;
ALTER TABLE aiworker_agent_goal RENAME TO mate_agent_goal;
ALTER TABLE aiworker_agent_goal_event RENAME TO mate_agent_goal_event;
ALTER TABLE aiworker_agent_provider_preference RENAME TO mate_agent_provider_preference;
ALTER TABLE aiworker_agent_skill RENAME TO mate_agent_skill;
ALTER TABLE aiworker_agent_team RENAME TO mate_agent_team;
ALTER TABLE aiworker_agent_team_member RENAME TO mate_agent_team_member;
ALTER TABLE aiworker_agent_tool RENAME TO mate_agent_tool;
ALTER TABLE aiworker_agent_wiki_kb RENAME TO mate_agent_wiki_kb;
ALTER TABLE aiworker_approval_grant RENAME TO mate_approval_grant;
ALTER TABLE aiworker_approval_resolution_log RENAME TO mate_approval_resolution_log;
ALTER TABLE aiworker_async_task RENAME TO mate_async_task;
ALTER TABLE aiworker_audit_event RENAME TO mate_audit_event;
ALTER TABLE aiworker_business_domain RENAME TO mate_business_domain;
ALTER TABLE aiworker_channel RENAME TO mate_channel;
ALTER TABLE aiworker_channel_session RENAME TO mate_channel_session;
ALTER TABLE aiworker_content_item RENAME TO mate_content_item;
ALTER TABLE aiworker_conversation RENAME TO mate_conversation;
ALTER TABLE aiworker_cron_job RENAME TO mate_cron_job;
ALTER TABLE aiworker_cron_job_run RENAME TO mate_cron_job_run;
ALTER TABLE aiworker_datasource RENAME TO mate_datasource;
ALTER TABLE aiworker_dream_report RENAME TO mate_dream_report;
ALTER TABLE aiworker_fact RENAME TO mate_fact;
ALTER TABLE aiworker_fact_contradiction RENAME TO mate_fact_contradiction;
ALTER TABLE aiworker_feature_flag RENAME TO mate_feature_flag;
ALTER TABLE aiworker_hook RENAME TO mate_hook;
ALTER TABLE aiworker_hook_run RENAME TO mate_hook_run;
ALTER TABLE aiworker_kb_api_key RENAME TO mate_kb_api_key;
ALTER TABLE aiworker_kb_api_key_binding RENAME TO mate_kb_api_key_binding;
ALTER TABLE aiworker_mcp_server RENAME TO mate_mcp_server;
ALTER TABLE aiworker_memory_recall RENAME TO mate_memory_recall;
ALTER TABLE aiworker_message RENAME TO mate_message;
ALTER TABLE aiworker_model_config RENAME TO mate_model_config;
ALTER TABLE aiworker_model_provider RENAME TO mate_model_provider;
ALTER TABLE aiworker_morning_card_seen RENAME TO mate_morning_card_seen;
ALTER TABLE aiworker_personal_access_token RENAME TO mate_personal_access_token;
ALTER TABLE aiworker_plan RENAME TO mate_plan;
ALTER TABLE aiworker_plugin RENAME TO mate_plugin;
ALTER TABLE aiworker_skill RENAME TO mate_skill;
ALTER TABLE aiworker_skill_file RENAME TO mate_skill_file;
ALTER TABLE aiworker_skill_routine_candidate RENAME TO mate_skill_routine_candidate;
ALTER TABLE aiworker_skill_secret RENAME TO mate_skill_secret;
ALTER TABLE aiworker_skill_snapshot RENAME TO mate_skill_snapshot;
ALTER TABLE aiworker_skill_usage_stat RENAME TO mate_skill_usage_stat;
ALTER TABLE aiworker_sub_plan RENAME TO mate_sub_plan;
ALTER TABLE aiworker_system_setting RENAME TO mate_system_setting;
ALTER TABLE aiworker_task_board_item RENAME TO mate_task_board_item;
ALTER TABLE aiworker_team_task RENAME TO mate_team_task;
ALTER TABLE aiworker_team_task_comment RENAME TO mate_team_task_comment;
ALTER TABLE aiworker_team_task_event RENAME TO mate_team_task_event;
ALTER TABLE aiworker_tool RENAME TO mate_tool;
ALTER TABLE aiworker_tool_approval RENAME TO mate_tool_approval;
ALTER TABLE aiworker_tool_guard_audit_log RENAME TO mate_tool_guard_audit_log;
ALTER TABLE aiworker_tool_guard_config RENAME TO mate_tool_guard_config;
ALTER TABLE aiworker_tool_guard_rule RENAME TO mate_tool_guard_rule;
ALTER TABLE aiworker_trigger RENAME TO mate_trigger;
ALTER TABLE aiworker_trigger_event RENAME TO mate_trigger_event;
ALTER TABLE aiworker_usage_daily RENAME TO mate_usage_daily;
ALTER TABLE aiworker_user RENAME TO mate_user;
ALTER TABLE aiworker_user_external_identity RENAME TO mate_user_external_identity;
ALTER TABLE aiworker_wiki_agent_page_type_permission RENAME TO mate_wiki_agent_page_type_permission;
ALTER TABLE aiworker_wiki_chunk RENAME TO mate_wiki_chunk;
ALTER TABLE aiworker_wiki_entity RENAME TO mate_wiki_entity;
ALTER TABLE aiworker_wiki_entity_mention RENAME TO mate_wiki_entity_mention;
ALTER TABLE aiworker_wiki_entity_relation RENAME TO mate_wiki_entity_relation;
ALTER TABLE aiworker_wiki_hot_cache RENAME TO mate_wiki_hot_cache;
ALTER TABLE aiworker_wiki_image_caption_cache RENAME TO mate_wiki_image_caption_cache;
ALTER TABLE aiworker_wiki_knowledge_base RENAME TO mate_wiki_knowledge_base;
ALTER TABLE aiworker_wiki_page RENAME TO mate_wiki_page;
ALTER TABLE aiworker_wiki_page_citation RENAME TO mate_wiki_page_citation;
ALTER TABLE aiworker_wiki_page_dependency RENAME TO mate_wiki_page_dependency;
ALTER TABLE aiworker_wiki_page_type_profile RENAME TO mate_wiki_page_type_profile;
ALTER TABLE aiworker_wiki_pipeline_definition RENAME TO mate_wiki_pipeline_definition;
ALTER TABLE aiworker_wiki_pipeline_run RENAME TO mate_wiki_pipeline_run;
ALTER TABLE aiworker_wiki_pipeline_step_run RENAME TO mate_wiki_pipeline_step_run;
ALTER TABLE aiworker_wiki_processing_job RENAME TO mate_wiki_processing_job;
ALTER TABLE aiworker_wiki_raw_material RENAME TO mate_wiki_raw_material;
ALTER TABLE aiworker_wiki_relation RENAME TO mate_wiki_relation;
ALTER TABLE aiworker_wiki_transformation RENAME TO mate_wiki_transformation;
ALTER TABLE aiworker_wiki_transformation_run RENAME TO mate_wiki_transformation_run;
ALTER TABLE aiworker_workflow RENAME TO mate_workflow;
ALTER TABLE aiworker_workflow_payload RENAME TO mate_workflow_payload;
ALTER TABLE aiworker_workflow_revision RENAME TO mate_workflow_revision;
ALTER TABLE aiworker_workflow_run RENAME TO mate_workflow_run;
ALTER TABLE aiworker_workflow_run_pause RENAME TO mate_workflow_run_pause;
ALTER TABLE aiworker_workflow_run_step RENAME TO mate_workflow_run_step;
ALTER TABLE aiworker_workspace RENAME TO mate_workspace;
ALTER TABLE aiworker_workspace_file RENAME TO mate_workspace_file;
ALTER TABLE aiworker_workspace_member RENAME TO mate_workspace_member;

INSERT INTO flyway_schema_history (installed_rank, version, description, type, script, checksum, installed_by, installed_on, execution_time, success)
SELECT installed_rank, version, description, type, script, checksum, installed_by, installed_on, execution_time, success
FROM legacy_recovery_flyway_failure WHERE version = '185' AND success = FALSE;

DELETE FROM flyway_schema_history WHERE version = '185' AND success = TRUE;

DROP TABLE legacy_recovery_flyway_failure;
