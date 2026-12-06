-- Run only against a stopped, disposable copy whose path contains "legacy-recovery".
-- This upgrades the pre-rename mate_* schema so Flyway can resume at V185.
SELECT 1 / CASE
  WHEN EXISTS (SELECT 1 FROM INFORMATION_SCHEMA.TABLES WHERE TABLE_NAME = 'mate_agent')
   AND EXISTS (SELECT 1 FROM INFORMATION_SCHEMA.TABLES WHERE TABLE_NAME = 'mate_workspace')
   AND NOT EXISTS (SELECT 1 FROM INFORMATION_SCHEMA.TABLES WHERE TABLE_NAME = 'aiworker_agent')
   AND EXISTS (SELECT 1 FROM flyway_schema_history WHERE version = '185' AND success = FALSE)
  THEN 1 ELSE 0 END AS legacy_schema_guard;

CREATE TABLE legacy_recovery_flyway_failure AS
SELECT * FROM flyway_schema_history WHERE version = '185' AND success = FALSE;

DELETE FROM flyway_schema_history WHERE version = '185' AND success = FALSE;

ALTER TABLE mate_acp_endpoint RENAME TO aiworker_acp_endpoint;
ALTER TABLE mate_agent RENAME TO aiworker_agent;
ALTER TABLE mate_agent_goal RENAME TO aiworker_agent_goal;
ALTER TABLE mate_agent_goal_event RENAME TO aiworker_agent_goal_event;
ALTER TABLE mate_agent_provider_preference RENAME TO aiworker_agent_provider_preference;
ALTER TABLE mate_agent_skill RENAME TO aiworker_agent_skill;
ALTER TABLE mate_agent_team RENAME TO aiworker_agent_team;
ALTER TABLE mate_agent_team_member RENAME TO aiworker_agent_team_member;
ALTER TABLE mate_agent_tool RENAME TO aiworker_agent_tool;
ALTER TABLE mate_agent_wiki_kb RENAME TO aiworker_agent_wiki_kb;
ALTER TABLE mate_approval_grant RENAME TO aiworker_approval_grant;
ALTER TABLE mate_approval_resolution_log RENAME TO aiworker_approval_resolution_log;
ALTER TABLE mate_async_task RENAME TO aiworker_async_task;
ALTER TABLE mate_audit_event RENAME TO aiworker_audit_event;
ALTER TABLE mate_business_domain RENAME TO aiworker_business_domain;
ALTER TABLE mate_channel RENAME TO aiworker_channel;
ALTER TABLE mate_channel_session RENAME TO aiworker_channel_session;
ALTER TABLE mate_content_item RENAME TO aiworker_content_item;
ALTER TABLE mate_conversation RENAME TO aiworker_conversation;
ALTER TABLE mate_cron_job RENAME TO aiworker_cron_job;
ALTER TABLE mate_cron_job_run RENAME TO aiworker_cron_job_run;
ALTER TABLE mate_datasource RENAME TO aiworker_datasource;
ALTER TABLE mate_dream_report RENAME TO aiworker_dream_report;
ALTER TABLE mate_fact RENAME TO aiworker_fact;
ALTER TABLE mate_fact_contradiction RENAME TO aiworker_fact_contradiction;
ALTER TABLE mate_feature_flag RENAME TO aiworker_feature_flag;
ALTER TABLE mate_hook RENAME TO aiworker_hook;
ALTER TABLE mate_hook_run RENAME TO aiworker_hook_run;
ALTER TABLE mate_kb_api_key RENAME TO aiworker_kb_api_key;
ALTER TABLE mate_kb_api_key_binding RENAME TO aiworker_kb_api_key_binding;
ALTER TABLE mate_mcp_server RENAME TO aiworker_mcp_server;
ALTER TABLE mate_memory_recall RENAME TO aiworker_memory_recall;
ALTER TABLE mate_message RENAME TO aiworker_message;
ALTER TABLE mate_model_config RENAME TO aiworker_model_config;
ALTER TABLE mate_model_provider RENAME TO aiworker_model_provider;
ALTER TABLE mate_morning_card_seen RENAME TO aiworker_morning_card_seen;
ALTER TABLE mate_personal_access_token RENAME TO aiworker_personal_access_token;
ALTER TABLE mate_plan RENAME TO aiworker_plan;
ALTER TABLE mate_plugin RENAME TO aiworker_plugin;
ALTER TABLE mate_skill RENAME TO aiworker_skill;
ALTER TABLE mate_skill_file RENAME TO aiworker_skill_file;
ALTER TABLE mate_skill_routine_candidate RENAME TO aiworker_skill_routine_candidate;
ALTER TABLE mate_skill_secret RENAME TO aiworker_skill_secret;
ALTER TABLE mate_skill_snapshot RENAME TO aiworker_skill_snapshot;
ALTER TABLE mate_skill_usage_stat RENAME TO aiworker_skill_usage_stat;
ALTER TABLE mate_sub_plan RENAME TO aiworker_sub_plan;
ALTER TABLE mate_system_setting RENAME TO aiworker_system_setting;
ALTER TABLE mate_task_board_item RENAME TO aiworker_task_board_item;
ALTER TABLE mate_team_task RENAME TO aiworker_team_task;
ALTER TABLE mate_team_task_comment RENAME TO aiworker_team_task_comment;
ALTER TABLE mate_team_task_event RENAME TO aiworker_team_task_event;
ALTER TABLE mate_tool RENAME TO aiworker_tool;
ALTER TABLE mate_tool_approval RENAME TO aiworker_tool_approval;
ALTER TABLE mate_tool_guard_audit_log RENAME TO aiworker_tool_guard_audit_log;
ALTER TABLE mate_tool_guard_config RENAME TO aiworker_tool_guard_config;
ALTER TABLE mate_tool_guard_rule RENAME TO aiworker_tool_guard_rule;
ALTER TABLE mate_trigger RENAME TO aiworker_trigger;
ALTER TABLE mate_trigger_event RENAME TO aiworker_trigger_event;
ALTER TABLE mate_usage_daily RENAME TO aiworker_usage_daily;
ALTER TABLE mate_user RENAME TO aiworker_user;
ALTER TABLE mate_user_external_identity RENAME TO aiworker_user_external_identity;
ALTER TABLE mate_wiki_agent_page_type_permission RENAME TO aiworker_wiki_agent_page_type_permission;
ALTER TABLE mate_wiki_chunk RENAME TO aiworker_wiki_chunk;
ALTER TABLE mate_wiki_entity RENAME TO aiworker_wiki_entity;
ALTER TABLE mate_wiki_entity_mention RENAME TO aiworker_wiki_entity_mention;
ALTER TABLE mate_wiki_entity_relation RENAME TO aiworker_wiki_entity_relation;
ALTER TABLE mate_wiki_hot_cache RENAME TO aiworker_wiki_hot_cache;
ALTER TABLE mate_wiki_image_caption_cache RENAME TO aiworker_wiki_image_caption_cache;
ALTER TABLE mate_wiki_knowledge_base RENAME TO aiworker_wiki_knowledge_base;
ALTER TABLE mate_wiki_page RENAME TO aiworker_wiki_page;
ALTER TABLE mate_wiki_page_citation RENAME TO aiworker_wiki_page_citation;
ALTER TABLE mate_wiki_page_dependency RENAME TO aiworker_wiki_page_dependency;
ALTER TABLE mate_wiki_page_type_profile RENAME TO aiworker_wiki_page_type_profile;
ALTER TABLE mate_wiki_pipeline_definition RENAME TO aiworker_wiki_pipeline_definition;
ALTER TABLE mate_wiki_pipeline_run RENAME TO aiworker_wiki_pipeline_run;
ALTER TABLE mate_wiki_pipeline_step_run RENAME TO aiworker_wiki_pipeline_step_run;
ALTER TABLE mate_wiki_processing_job RENAME TO aiworker_wiki_processing_job;
ALTER TABLE mate_wiki_raw_material RENAME TO aiworker_wiki_raw_material;
ALTER TABLE mate_wiki_relation RENAME TO aiworker_wiki_relation;
ALTER TABLE mate_wiki_transformation RENAME TO aiworker_wiki_transformation;
ALTER TABLE mate_wiki_transformation_run RENAME TO aiworker_wiki_transformation_run;
ALTER TABLE mate_workflow RENAME TO aiworker_workflow;
ALTER TABLE mate_workflow_payload RENAME TO aiworker_workflow_payload;
ALTER TABLE mate_workflow_revision RENAME TO aiworker_workflow_revision;
ALTER TABLE mate_workflow_run RENAME TO aiworker_workflow_run;
ALTER TABLE mate_workflow_run_pause RENAME TO aiworker_workflow_run_pause;
ALTER TABLE mate_workflow_run_step RENAME TO aiworker_workflow_run_step;
ALTER TABLE mate_workspace RENAME TO aiworker_workspace;
ALTER TABLE mate_workspace_file RENAME TO aiworker_workspace_file;
ALTER TABLE mate_workspace_member RENAME TO aiworker_workspace_member;
