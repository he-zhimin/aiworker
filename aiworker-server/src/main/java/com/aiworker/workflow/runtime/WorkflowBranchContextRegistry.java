package com.aiworker.workflow.runtime;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Conversation-id keyed bridge between the workflow runner and tools. Tools
 * only receive a conversation id (through ChatOrigin/ToolContext), so the
 * frozen branch context is looked up by that id when a shell process starts.
 */
public final class WorkflowBranchContextRegistry {

    public static final String WORK_BRANCH = "AIWORKER_WORK_BRANCH";
    public static final String BASE_BRANCH = "AIWORKER_BASE_BRANCH";
    public static final String INTEGRATE_BRANCH = "AIWORKER_INTEGRATE_BRANCH";
    public static final String TARGET_BRANCH = "AIWORKER_TARGET_BRANCH";
    public static final String REPOSITORY = "AIWORKER_REPOSITORY";
    public static final String PROJECT_ID = "AIWORKER_PROJECT_ID";

    private static final Map<String, Map<String, String>> CONTEXTS = new ConcurrentHashMap<>();

    private WorkflowBranchContextRegistry() {}

    public static void register(String conversationId, WorkflowRunContext context) {
        if (conversationId == null || conversationId.isBlank() || context == null) return;
        Map<String, Object> inputs = context.inputs();
        Map<String, String> env = new LinkedHashMap<>();
        put(env, WORK_BRANCH, inputs.get("branch"));
        put(env, BASE_BRANCH, inputs.get("sourceBranch"));
        put(env, INTEGRATE_BRANCH, inputs.get("testBranch"));
        put(env, TARGET_BRANCH, inputs.get("targetBranch"));
        put(env, REPOSITORY, inputs.get("repository"));
        put(env, PROJECT_ID, inputs.get("projectId"));
        if (!env.isEmpty()) CONTEXTS.put(conversationId, Map.copyOf(env));
    }

    public static void clear(String conversationId) {
        if (conversationId != null) CONTEXTS.remove(conversationId);
    }

    public static void applyTo(Map<String, String> processEnv, String conversationId) {
        if (processEnv == null || conversationId == null) return;
        Map<String, String> branchEnv = CONTEXTS.get(conversationId);
        if (branchEnv != null) processEnv.putAll(branchEnv);
    }

    private static void put(Map<String, String> env, String key, Object value) {
        if (value != null && !String.valueOf(value).isBlank()) {
            env.put(key, String.valueOf(value));
        }
    }
}
