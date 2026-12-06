package com.aiworker.workflow.evaluation;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SuggestionEngineTest {

    private final SuggestionEngine engine = new SuggestionEngine();

    @Test
    void retriesAtLeastTwoSuggestNodePolicyUpdate() {
        EvaluationInputs inputs = inputs()
                .attempts(List.of(
                        attempt("build", 1, "failed"),
                        attempt("build", 2, "failed"),
                        attempt("build", 3, "completed")))
                .build();

        List<SuggestedChange> changes = engine.generate(inputs);

        SuggestedChange change = find(changes, SuggestionType.NODE_POLICY_UPDATE);
        assertEquals("build", change.target().get("nodeName"));
        assertEquals(2, change.payload().get("maxAttemptsDelta"));
        @SuppressWarnings("unchecked")
        Map evidence = (Map) change.payload().get("evidence");
        assertEquals(3, evidence.get("retries"));
        assertTrue(change.rationale().contains("build"), change.rationale());
    }

    @Test
    void highToolFailureRateSuggestsRolePromptAppend() {
        EvaluationInputs inputs = inputs()
                .toolCalls(List.of(
                        tool("review", true), tool("review", true),
                        tool("review", true), tool("review", false), tool("review", false)))
                .build();

        List<SuggestedChange> changes = engine.generate(inputs);

        SuggestedChange change = find(changes, SuggestionType.ROLE_PROMPT_APPEND);
        assertEquals("review", change.target().get("nodeName"));
        assertTrue(change.payload().get("append") instanceof String);
        assertTrue(change.rationale().contains("review"), change.rationale());
    }

    @Test
    void lowVolumeOrLowFailureRateProducesNoRoleSuggestion() {
        EvaluationInputs inputs = inputs()
                .toolCalls(List.of(tool("review", true), tool("review", false),
                        tool("review", true), tool("review", true)))
                .build();

        List<SuggestedChange> changes = engine.generate(inputs);

        assertTrue(changes.stream().noneMatch(c -> c.type() == SuggestionType.ROLE_PROMPT_APPEND),
                "four calls at 25% is below the suggestion threshold");
    }

    @Test
    void incompleteDeliveryWithoutGateSuggestsGateAdd() {
        EvaluationInputs inputs = inputs()
                .deliveries(List.of(new EvaluationInputs.DeliveryFact(true),
                        new EvaluationInputs.DeliveryFact(false)))
                .build();

        List<SuggestedChange> changes = engine.generate(inputs);

        SuggestedChange change = find(changes, SuggestionType.GATE_ADD);
        assertEquals("before_publish", change.payload().get("stage"));
        assertTrue(change.rationale().contains("gate"), change.rationale());
    }

    @Test
    void timedOutGateSuggestsRemoval() {
        EvaluationInputs inputs = inputs()
                .gates(List.of(new EvaluationInputs.GateFact("build", 9L, "unit-tests",
                        "before_publish", "gate_failed", true, 60_000L)))
                .build();

        List<SuggestedChange> changes = engine.generate(inputs);

        SuggestedChange change = find(changes, SuggestionType.GATE_REMOVE);
        assertEquals(9L, change.target().get("gateId"));
        assertTrue(change.rationale().contains("unit-tests"), change.rationale());
    }

    @Test
    void healthyRunProducesNoSuggestions() {
        EvaluationInputs inputs = inputs()
                .attempts(List.of(attempt("build", 1, "completed")))
                .toolCalls(List.of(tool("build", true)))
                .deliveries(List.of(new EvaluationInputs.DeliveryFact(true)))
                .gates(List.of(new EvaluationInputs.GateFact("build", 9L, "unit-tests",
                        "before_publish", "gate_passed", false, 1_000L)))
                .build();

        assertTrue(engine.generate(inputs).isEmpty());
    }

    private static SuggestedChange find(List<SuggestedChange> changes, SuggestionType type) {
        return changes.stream().filter(c -> c.type() == type).findFirst()
                .orElseThrow(() -> new AssertionError("missing suggestion " + type + " in " + changes));
    }

    private static EvaluationInputs.AttemptFact attempt(String node, int attemptNo, String state) {
        return new EvaluationInputs.AttemptFact(node, attemptNo, 0, state);
    }

    private static EvaluationInputs.ToolFact tool(String node, boolean success) {
        return new EvaluationInputs.ToolFact(node, "shell", "hash-" + node, success);
    }

    private static InputsBuilder inputs() {
        return new InputsBuilder();
    }

    private static final class InputsBuilder {
        private final List<EvaluationInputs.AttemptFact> attempts = new ArrayList<>();
        private List<EvaluationInputs.ToolFact> toolCalls = List.of();
        private List<EvaluationInputs.GateFact> gates = List.of();
        private List<EvaluationInputs.DeliveryFact> deliveries = List.of();

        InputsBuilder attempts(List<EvaluationInputs.AttemptFact> value) {
            attempts.addAll(value);
            return this;
        }

        InputsBuilder toolCalls(List<EvaluationInputs.ToolFact> value) {
            toolCalls = value;
            return this;
        }

        InputsBuilder gates(List<EvaluationInputs.GateFact> value) {
            gates = value;
            return this;
        }

        InputsBuilder deliveries(List<EvaluationInputs.DeliveryFact> value) {
            deliveries = value;
            return this;
        }

        EvaluationInputs build() {
            return new EvaluationInputs(7L, 3L, 2L, 42L, "completed", 0,
                    List.of(), attempts, toolCalls, List.of(), gates, List.of(), deliveries,
                    new EvaluationInputs.RunTiming(1_000L, 0L));
        }
    }
}
