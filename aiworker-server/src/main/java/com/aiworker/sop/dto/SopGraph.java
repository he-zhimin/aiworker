package com.aiworker.sop.dto;

import com.fasterxml.jackson.annotation.JsonAlias;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import lombok.Data;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * SOP graph: a conversational state machine with one entry node and one or
 * more terminal nodes. Edges may carry a condition/label that the LLM uses
 * when choosing the next node.
 */
@Data
@JsonIgnoreProperties(ignoreUnknown = true)
public class SopGraph {

    @JsonAlias("schema_version")
    private String schemaVersion = "1";

    /** StaffDeck-style stable skill identifier; AIWorker uses the DB id too. */
    @JsonAlias("skill_id")
    private String skillId;

    private String name;

    private String description;

    @JsonAlias("business_domain")
    private String businessDomain;

    @JsonAlias("capability_scope")
    private String capabilityScope;

    @JsonAlias("step_timeout_seconds")
    private Integer stepTimeoutSeconds;

    /** StaffDeck-style trigger intents; SopService falls back to this when the
     *  create request did not carry a separate trigger list. */
    @JsonAlias("trigger_intents")
    private List<String> triggerIntents = new ArrayList<>();

    /** Phrasings users may use; complements the entity's trigger intents. */
    @JsonAlias("user_utterance_examples")
    private List<String> userUtteranceExamples = new ArrayList<>();

    private List<String> goal = new ArrayList<>();

    @JsonAlias("required_info")
    private List<String> requiredInfo = new ArrayList<>();

    @JsonAlias("slot_filling_policy")
    private Map<String, Object> slotFillingPolicy = new LinkedHashMap<>();

    @JsonAlias("response_rules")
    private List<String> responseRules = new ArrayList<>();

    @JsonAlias("start_node_id")
    private String startNodeId;

    @JsonAlias("terminal_node_ids")
    private List<String> terminalNodeIds = new ArrayList<>();

    private List<SopNode> nodes = new ArrayList<>();

    private List<SopEdge> edges = new ArrayList<>();

    /** Free-form interruption policy (e.g. allowed side questions). */
    @JsonAlias("interruption_policy")
    private Map<String, Object> interruptionPolicy = new LinkedHashMap<>();
}