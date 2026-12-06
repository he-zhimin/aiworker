package com.aiworker.sop.dto;

import com.fasterxml.jackson.annotation.JsonAlias;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import lombok.Data;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * One SOP node. The LLM only ever sees the current node and its direct
 * successors, so {@code instruction} should be self-contained.
 */
@Data
@JsonIgnoreProperties(ignoreUnknown = true)
public class SopNode {

    /** collect_info | response | action | subflow | handoff | terminal */
    private String type = "collect_info";

    @JsonAlias("node_id")
    private String nodeId;

    private String name;

    private String instruction;

    private boolean optional;

    /** Optional condition hint shown to the model for this node. */
    private String condition;

    /** User fields this node is responsible for collecting. */
    @JsonAlias("expected_user_info")
    private List<String> expectedInfo = new ArrayList<>();

    /**
     * Allowed conversational actions: {@code ask_user}, {@code advance},
     * {@code reply}, {@code handoff_human}, {@code call_tool:<name>}.
     */
    @JsonAlias("allowed_actions")
    private List<String> allowedActions = new ArrayList<>();

    /**
     * Explicit tool allowlist for this node. When empty, the node inherits
     * the agent's tool bindings. When non-empty, only these tool names (plus
     * system-level tools) may run while the node is active.
     */
    private List<String> allowedTools = new ArrayList<>();

    /** Optional knowledge scope hint; consumed by the prompt today. */
    @JsonAlias("knowledge_scope")
    private Map<String, Object> knowledgeScope = new LinkedHashMap<>();

    /** StaffDeck-compatible capability references (selected + required). */
    @JsonAlias("capability_refs")
    private SopCapabilityRefs capabilityRefs = new SopCapabilityRefs();

    /** StaffDeck-compatible retry policy; surfaced in the node prompt. */
    @JsonAlias("retry_policy")
    private Map<String, Object> retryPolicy = new LinkedHashMap<>();

    /** Child SOP id for {@code type=subflow}. */
    @JsonAlias("sub_sop_id")
    private String subSopId;

    /** Optional human assignee for handoff nodes. */
    @JsonAlias("assignee_user_id")
    private Long assigneeUserId;

    /** Optional notification channel for handoff nodes. */
    @JsonAlias("assignee_notify_channel")
    private String assigneeNotifyChannel;

    private Map<String, Object> metadata = new LinkedHashMap<>();
}