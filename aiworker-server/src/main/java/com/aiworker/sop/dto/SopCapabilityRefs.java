package com.aiworker.sop.dto;

import com.fasterxml.jackson.annotation.JsonAlias;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import lombok.Data;

import java.util.ArrayList;
import java.util.List;

/**
 * StaffDeck-compatible capability references for a SOP node.
 *
 * <p>Mirrors {@code SkillCapabilityRefs}: selected capabilities plus the
 * subset that is mandatory for the node. AIWorker currently enforces
 * {@code toolIds} at runtime (merged into the node tool allowlist) and
 * surfaces the rest in the node prompt; general-skill bindings are not yet a
 * first-class runtime concept.
 */
@Data
@JsonIgnoreProperties(ignoreUnknown = true)
public class SopCapabilityRefs {

    @JsonAlias("general_skill_ids")
    private List<String> generalSkillIds = new ArrayList<>();

    @JsonAlias("tool_ids")
    private List<String> toolIds = new ArrayList<>();

    @JsonAlias("knowledge_base_ids")
    private List<String> knowledgeBaseIds = new ArrayList<>();

    @JsonAlias("required_general_skill_ids")
    private List<String> requiredGeneralSkillIds = new ArrayList<>();

    @JsonAlias("required_tool_ids")
    private List<String> requiredToolIds = new ArrayList<>();

    @JsonAlias("required_knowledge_base_ids")
    private List<String> requiredKnowledgeBaseIds = new ArrayList<>();
}