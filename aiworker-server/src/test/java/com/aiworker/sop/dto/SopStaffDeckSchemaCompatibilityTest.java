package com.aiworker.sop.dto;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import com.aiworker.sop.service.SopGraphValidator;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class SopStaffDeckSchemaCompatibilityTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    @DisplayName("parses a StaffDeck-style SkillCard JSON with snake_case keys")
    void parsesStaffDeckJson() throws Exception {
        String json = """
                {
                  "skill_id": "request.refund",
                  "name": "退款受理",
                  "version": "1.0.0",
                  "business_domain": "aftersales",
                  "capability_scope": "general",
                  "step_timeout_seconds": 120,
                  "description": "受理退款申请",
                  "trigger_intents": ["申请退款", "退款"],
                  "user_utterance_examples": ["我要退款"],
                  "goal": ["完成退款受理"],
                  "required_info": ["order_id"],
                  "slot_filling_policy": {"order_id": "required"},
                  "response_rules": ["必须给出明确结论"],
                  "start_node_id": "collect",
                  "terminal_node_ids": ["done"],
                  "nodes": [
                    {
                      "node_id": "collect",
                      "type": "collect_info",
                      "name": "收集订单号",
                      "instruction": "向用户收集订单号",
                      "expected_user_info": ["order_id"],
                      "allowed_actions": ["ask_user", "advance"],
                      "knowledge_scope": {"kbId": "1", "concepts": ["rules/refund"]},
                      "capability_refs": {
                        "general_skill_ids": [],
                        "tool_ids": ["wiki_search_pages"],
                        "knowledge_base_ids": ["1"],
                        "required_tool_ids": ["wiki_search_pages"],
                        "required_knowledge_base_ids": ["1"]
                      },
                      "retry_policy": {"max": 2},
                      "assignee_notify_channel": "feishu"
                    },
                    {
                      "node_id": "done",
                      "type": "terminal",
                      "name": "完成",
                      "instruction": "反馈结果",
                      "allowed_actions": ["reply"]
                    }
                  ],
                  "edges": [
                    {"source_node_id": "collect", "next_node_id": "done",
                     "condition": "信息齐全", "priority": 1, "label": "ok"}
                  ]
                }
                """;

        SopGraph graph = objectMapper.readValue(json, SopGraph.class);

        assertThat(graph.getSkillId()).isEqualTo("request.refund");
        assertThat(graph.getBusinessDomain()).isEqualTo("aftersales");
        assertThat(graph.getCapabilityScope()).isEqualTo("general");
        assertThat(graph.getStepTimeoutSeconds()).isEqualTo(120);
        assertThat(graph.getTriggerIntents()).containsExactly("申请退款", "退款");
        assertThat(graph.getUserUtteranceExamples()).containsExactly("我要退款");
        assertThat(graph.getGoal()).containsExactly("完成退款受理");
        assertThat(graph.getRequiredInfo()).containsExactly("order_id");
        assertThat(graph.getSlotFillingPolicy()).containsKey("order_id");
        assertThat(graph.getResponseRules()).containsExactly("必须给出明确结论");
        assertThat(graph.getStartNodeId()).isEqualTo("collect");
        assertThat(graph.getTerminalNodeIds()).containsExactly("done");

        SopNode collect = graph.getNodes().get(0);
        assertThat(collect.getNodeId()).isEqualTo("collect");
        assertThat(collect.getExpectedInfo()).containsExactly("order_id");
        assertThat(collect.getAllowedActions()).containsExactly("ask_user", "advance");
        assertThat(collect.getKnowledgeScope()).containsKey("kbId");
        assertThat(collect.getCapabilityRefs().getToolIds()).containsExactly("wiki_search_pages");
        assertThat(collect.getCapabilityRefs().getKnowledgeBaseIds()).containsExactly("1");
        assertThat(collect.getRetryPolicy()).containsKey("max");
        assertThat(collect.getAssigneeNotifyChannel()).isEqualTo("feishu");

        SopEdge edge = graph.getEdges().get(0);
        assertThat(edge.getFrom()).isEqualTo("collect");
        assertThat(edge.getTo()).isEqualTo("done");
        assertThat(edge.getPriority()).isEqualTo(1);
        assertThat(edge.getLabel()).isEqualTo("ok");

        assertThat(new SopGraphValidator().validate(graph).valid()).isTrue();
    }

    @Test
    @DisplayName("rejects required capability refs that are not in the selected set")
    void rejectsInvalidRequiredRefs() {
        SopGraph graph = new SopGraph();
        SopNode start = new SopNode();
        start.setNodeId("start");
        start.setName("start");
        start.setInstruction("do");
        SopCapabilityRefs refs = new SopCapabilityRefs();
        refs.setRequiredToolIds(List.of("missing-tool"));
        start.setCapabilityRefs(refs);
        SopNode done = new SopNode();
        done.setNodeId("done");
        done.setType("terminal");
        done.setName("done");
        graph.setStartNodeId("start");
        graph.setTerminalNodeIds(List.of("done"));
        graph.setNodes(List.of(start, done));
        SopEdge edge = new SopEdge();
        edge.setFrom("start");
        edge.setTo("done");
        graph.setEdges(List.of(edge));

        assertThat(new SopGraphValidator().validate(graph).valid()).isFalse();
    }
}