package com.aiworker.workflow.evaluation;

import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * Rule-based suggestion engine. Every rule fires only when evidence crosses
 * a stated threshold, and carries the evidence ids that triggered it.
 *
 * <ul>
 *   <li>≥2 retries on a node ⇒ {@code NODE_POLICY_UPDATE} raising max attempts by 2.</li>
 *   <li>≥5 tool calls on a node with ≥30% failures ⇒ {@code ROLE_PROMPT_APPEND}.</li>
 *   <li>Incomplete delivery with no passed before-publish gate ⇒ {@code GATE_ADD}.</li>
 *   <li>A gate that timed out in this run ⇒ {@code GATE_REMOVE}.</li>
 * </ul>
 */
@Service
public class SuggestionEngine {

    public List<SuggestedChange> generate(EvaluationInputs inputs) {
        RunMetrics metrics = RunMetrics.compute(inputs);
        List<SuggestedChange> changes = new ArrayList<>();

        for (Map.Entry<String, Integer> retry : retriesByNode(inputs).entrySet()) {
            if (retry.getValue() < 2) continue;
            String node = retry.getKey();
            Map<String, Object> payload = new HashMap<>();
            payload.put("maxAttemptsDelta", 2);
            payload.put("evidence", evidence(inputs, "retries", retry.getValue()));
            changes.add(new SuggestedChange(SuggestionType.NODE_POLICY_UPDATE,
                    Map.of("nodeName", node), payload,
                    "node " + node + " needed " + retry.getValue()
                            + " retries in run " + inputs.runId() + "; raise maxAttempts"));
        }

        for (Map.Entry<String, int[]> stat : toolStatsByNode(inputs).entrySet()) {
            int calls = stat.getValue()[0];
            int failures = stat.getValue()[1];
            if (calls < 5 || (double) failures / calls < 0.3) continue;
            String node = stat.getKey();
            Map<String, Object> payload = new HashMap<>();
            payload.put("append", "Before calling tools, restate the task, verify arguments, "
                    + "and avoid repeating a call that already failed.");
            Map<String, Object> evidence = evidence(inputs, "toolFailures", failures);
            evidence.put("toolCalls", calls);
            payload.put("evidence", evidence);
            changes.add(new SuggestedChange(SuggestionType.ROLE_PROMPT_APPEND,
                    Map.of("nodeName", node), payload,
                    "node " + node + " failed " + failures + "/" + calls
                            + " tool calls in run " + inputs.runId()));
        }

        RunMetrics.DeliveryCompleteness delivery = metrics.deliveryCompleteness();
        boolean deliveryIncomplete = delivery.deliveries() > 0
                && delivery.mergedDeliveries() < delivery.deliveries();
        if (deliveryIncomplete && !delivery.beforePublishGatePassed()) {
            String node = lastNode(inputs);
            Map<String, Object> payload = new HashMap<>();
            payload.put("name", "before_publish_delivery_gate");
            payload.put("mode", "command");
            payload.put("stage", "before_publish");
            payload.put("commandText", "git status --porcelain");
            payload.put("onFailure", "warn");
            payload.put("timeoutSecs", 60);
            payload.put("evidence", evidence(inputs, "unmergedDeliveries",
                    delivery.deliveries() - delivery.mergedDeliveries()));
            changes.add(new SuggestedChange(SuggestionType.GATE_ADD,
                    Map.of("nodeName", node), payload,
                    "run " + inputs.runId() + " delivered " + delivery.mergedDeliveries() + "/"
                            + delivery.deliveries() + " merges without a before-publish gate"));
        }

        Set<String> removed = new HashSet<>();
        for (EvaluationInputs.GateFact gate : inputs.gates()) {
            if (!gate.timedOut()) continue;
            if (gate.gateId() != null && !removed.add(String.valueOf(gate.gateId()))) continue;
            Map<String, Object> target = new HashMap<>();
            if (gate.gateId() != null) target.put("gateId", gate.gateId());
            if (gate.gateName() != null) target.put("gateName", gate.gateName());
            if (gate.nodeName() != null) target.put("nodeName", gate.nodeName());
            Map<String, Object> payload = new HashMap<>();
            payload.put("gateId", gate.gateId());
            Map<String, Object> evidence = evidence(inputs, "gateDurationMs", gate.durationMs());
            evidence.put("phase", gate.phase());
            payload.put("evidence", evidence);
            changes.add(new SuggestedChange(SuggestionType.GATE_REMOVE, target, payload,
                    "gate " + gate.gateName() + " timed out in run " + inputs.runId()
                            + "; remove or replace it"));
        }
        return changes;
    }

    private static TreeMap<String, Integer> retriesByNode(EvaluationInputs inputs) {
        TreeMap<String, Integer> retries = new TreeMap<>();
        for (EvaluationInputs.AttemptFact attempt : inputs.attempts()) {
            if (attempt.nodeName() == null) continue;
            retries.merge(attempt.nodeName(), Math.max(0, attempt.attemptNo() - 1), Integer::sum);
        }
        return retries;
    }

    private static Map<String, int[]> toolStatsByNode(EvaluationInputs inputs) {
        Map<String, int[]> stats = new TreeMap<>();
        for (EvaluationInputs.ToolFact call : inputs.toolCalls()) {
            if (call.nodeName() == null) continue;
            int[] stat = stats.computeIfAbsent(call.nodeName(), k -> new int[2]);
            stat[0]++;
            if (!call.success()) stat[1]++;
        }
        return stats;
    }

    private static String lastNode(EvaluationInputs inputs) {
        if (!inputs.steps().isEmpty()) {
            String node = inputs.steps().get(inputs.steps().size() - 1).nodeName();
            if (node != null) return node;
        }
        TreeMap<String, Integer> nodes = retriesByNode(inputs);
        return nodes.isEmpty() ? "workflow" : nodes.lastKey();
    }

    private static Map<String, Object> evidence(EvaluationInputs inputs, String key, Object value) {
        Map<String, Object> evidence = new HashMap<>();
        evidence.put("runId", inputs.runId());
        evidence.put("workflowId", inputs.workflowId());
        evidence.put(key, value);
        return evidence;
    }
}
