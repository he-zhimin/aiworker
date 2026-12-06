package com.aiworker.channel.web;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Pins that sub-agent delegation events (which bypass the normal
 * {@code StreamDelta} channel) still land in the persisted
 * {@code metadata.segments} timeline, so the run-overview rail survives a
 * post-turn DB refresh and a page reload.
 */
class AgentStreamAccumulatorDelegationTest {

    private static final AgentStreamAccumulator.Sink NOOP_SINK = new AgentStreamAccumulator.Sink() {
        @Override public void broadcast(String conversationId, String eventName, Object payload) { }
        @Override public void updatePhase(String conversationId, String phase) { }
    };

    private static JsonNode segmentsOf(AgentStreamAccumulator acc, ObjectMapper mapper) throws Exception {
        return mapper.readTree(acc.toMetadataJson()).path("segments");
    }

    @Test
    @DisplayName("delegation start/progress/end round-trips into a → segment")
    void singleDelegationPersists() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        AgentStreamAccumulator acc = new AgentStreamAccumulator(mapper, NOOP_SINK);

        Map<String, Object> start = new LinkedHashMap<>();
        start.put("subagentId", "sa-1");
        start.put("childConversationId", "child-conv-1");
        start.put("depth", 1);
        start.put("childAgentName", "Researcher");
        start.put("task", "查资料");
        acc.acceptDelegationEvent("delegation_start", start);

        acc.acceptDelegationEvent("delegation_progress", Map.of(
                "subagentId", "sa-1",
                "childConversationId", "child-conv-1",
                "originalEvent", "tool_call_started",
                "data", Map.of("toolName", "search", "arguments", "{}")));
        acc.acceptDelegationEvent("delegation_progress", Map.of(
                "subagentId", "sa-1",
                "childConversationId", "child-conv-1",
                "originalEvent", "plan_created",
                "data", Map.of("planId", 1, "steps", List.of("a", "b"))));
        acc.acceptDelegationEvent("delegation_end", Map.of(
                "subagentId", "sa-1",
                "success", true,
                "resultPreview", "done"));

        JsonNode segment = segmentsOf(acc, mapper).get(0);
        assertEquals("tool_call", segment.path("type").asText());
        assertEquals("→ Researcher", segment.path("toolName").asText());
        assertEquals("查资料", segment.path("toolArgs").asText());
        assertEquals("completed", segment.path("status").asText());
        assertEquals("done", segment.path("toolResult").asText());
        assertEquals("search", segment.path("childTimeline").path("tools").get(0).path("name").asText());
        assertEquals(2, segment.path("childTimeline").path("plan").path("steps").size());
    }

    @Test
    @DisplayName("parallel delegation fans out to one segment per child")
    void parallelDelegationPersists() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        AgentStreamAccumulator acc = new AgentStreamAccumulator(mapper, NOOP_SINK);

        acc.acceptDelegationEvent("delegation_start", Map.of(
                "parallel", true,
                "children", List.of(
                        Map.of("subagentId", "a", "childConversationId", "c-a",
                                "childAgentName", "Alpha", "task", "t1", "depth", 1),
                        Map.of("subagentId", "b", "childConversationId", "c-b",
                                "childAgentName", "Beta", "task", "t2", "depth", 1))));
        acc.acceptDelegationEvent("delegation_end", Map.of(
                "parallel", true,
                "success", true,
                "childResults", List.of(Map.of(
                        "subagentId", "a", "success", true, "resultPreview", "ok"))));

        JsonNode segments = segmentsOf(acc, mapper);
        assertEquals(2, segments.size());
        assertEquals("→ Alpha", segments.get(0).path("toolName").asText());
        assertEquals("completed", segments.get(0).path("status").asText());
        assertEquals("ok", segments.get(0).path("toolResult").asText());
        assertEquals("→ Beta", segments.get(1).path("toolName").asText());
        assertEquals("completed", segments.get(1).path("status").asText(),
                "children without an explicit result still settle at delegation_end");
    }

    @Test
    @DisplayName("async spawn is marked so the rail renders a detached task")
    void asyncSpawnMarksFlag() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        AgentStreamAccumulator acc = new AgentStreamAccumulator(mapper, NOOP_SINK);

        acc.acceptDelegationEvent("delegation_async_spawned", Map.of(
                "subagentId", "async-1",
                "childConversationId", "child-conv-9",
                "childAgentName", "Worker",
                "task", "后台处理",
                "depth", 1));

        JsonNode segment = segmentsOf(acc, mapper).get(0);
        assertEquals("→ Worker", segment.path("toolName").asText());
        assertTrue(segment.path("delegationAsync").asBoolean());
        assertEquals("running", segment.path("status").asText());
    }

    @Test
    @DisplayName("a duplicate delegation_start does not create a second segment")
    void duplicateStartDeduped() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        AgentStreamAccumulator acc = new AgentStreamAccumulator(mapper, NOOP_SINK);

        Map<String, Object> start = new LinkedHashMap<>();
        start.put("subagentId", "dup");
        start.put("childConversationId", "c-dup");
        start.put("childAgentName", "Researcher");
        start.put("task", "t");
        start.put("depth", 1);
        acc.acceptDelegationEvent("delegation_start", start);
        acc.acceptDelegationEvent("delegation_start", start);

        assertEquals(1, segmentsOf(acc, mapper).size());
    }
}