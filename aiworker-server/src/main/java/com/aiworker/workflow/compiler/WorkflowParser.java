package com.aiworker.workflow.compiler;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Component;
import com.aiworker.workflow.artifact.ArtifactContract;
import com.aiworker.workflow.artifact.ArtifactFileSpec;
import com.aiworker.workflow.compiler.ir.EdgeKind;
import com.aiworker.workflow.compiler.ir.ErrorMode;
import com.aiworker.workflow.compiler.ir.NodeKind;
import com.aiworker.workflow.compiler.ir.ReworkPolicy;
import com.aiworker.workflow.compiler.ir.StepMode;
import com.aiworker.workflow.compiler.ir.WorkflowEdge;
import com.aiworker.workflow.compiler.ir.WorkflowGraph;
import com.aiworker.workflow.compiler.ir.WorkflowInput;
import com.aiworker.workflow.compiler.ir.WorkflowStep;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;

/**
 * Parse the workflow JSON wire format into the immutable {@link WorkflowGraph}
 * IR. The parser is structural-only: it surfaces malformed JSON and unknown
 * mode types as {@link WorkflowParseException}s but does not run schema /
 * expression / ACL validation — those passes consume the IR and emit
 * {@link CompileError}s.
 *
 * <p>Field naming matches the wire format documented in the workflow design
 * (see {@code aiworker_workflow_revision.graph_json}).
 */
@Component
public class WorkflowParser {

    private final ObjectMapper objectMapper;

    public WorkflowParser(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    public WorkflowGraph parse(String json) {
        if (json == null || json.isBlank()) {
            throw new WorkflowParseException("workflow definition is empty");
        }
        JsonNode root;
        try {
            root = objectMapper.readTree(json);
        } catch (Exception e) {
            throw new WorkflowParseException("workflow JSON is not parseable: " + e.getMessage(), e);
        }
        if (!root.isObject()) {
            throw new WorkflowParseException("workflow definition root must be a JSON object");
        }

        String schemaVersion = textOrNull(root.get("schemaVersion"));
        boolean v2 = "2.0".equals(schemaVersion);
        if (!v2 && (root.has("edges") || root.has("nodeKind") || root.has("reworkPolicy"))) {
            throw new WorkflowParseException("edges, nodeKind and reworkPolicy are only supported in schemaVersion 2.0");
        }
        List<WorkflowInput> inputs = parseInputs(root.get("inputs"));
        List<WorkflowStep> steps = parseSteps(root.get("steps"), v2);
        List<WorkflowEdge> edges = v2 ? parseEdges(root.get("edges")) : List.of();

        return new WorkflowGraph(schemaVersion, inputs, steps, edges);
    }

    private List<WorkflowInput> parseInputs(JsonNode node) {
        if (node == null || node.isNull()) {
            return List.of();
        }
        if (!node.isArray()) {
            throw new WorkflowParseException("inputs must be a JSON array");
        }
        List<WorkflowInput> out = new ArrayList<>(node.size());
        for (int i = 0; i < node.size(); i++) {
            JsonNode entry = node.get(i);
            if (!entry.isObject()) {
                throw new WorkflowParseException("inputs[" + i + "] must be a JSON object");
            }
            out.add(new WorkflowInput(
                    textOrNull(entry.get("name")),
                    textOrNull(entry.get("type"))
            ));
        }
        return out;
    }

    private List<WorkflowStep> parseSteps(JsonNode node, boolean v2) {
        if (node == null || node.isNull()) {
            return List.of();
        }
        if (!node.isArray()) {
            throw new WorkflowParseException("steps must be a JSON array");
        }
        List<WorkflowStep> out = new ArrayList<>(node.size());
        for (int i = 0; i < node.size(); i++) {
            JsonNode raw = node.get(i);
            if (!raw.isObject()) {
                throw new WorkflowParseException("steps[" + i + "] must be a JSON object");
            }
            out.add(parseStep(raw, i, v2));
        }
        return out;
    }

    private List<WorkflowEdge> parseEdges(JsonNode node) {
        if (node == null || node.isNull()) {
            return List.of();
        }
        if (!node.isArray()) {
            throw new WorkflowParseException("edges must be a JSON array in schemaVersion 2.0");
        }
        List<WorkflowEdge> out = new ArrayList<>(node.size());
        for (int i = 0; i < node.size(); i++) {
            JsonNode edge = node.get(i);
            if (!edge.isObject()) {
                throw new WorkflowParseException("edges[" + i + "] must be a JSON object");
            }
            String from = textOrNull(edge.get("from"));
            String to = textOrNull(edge.get("to"));
            String kind = textOrNull(edge.get("kind"));
            if (from == null || from.isBlank() || to == null || to.isBlank()) {
                throw new WorkflowParseException("edges[" + i + "] requires non-blank from and to");
            }
            EdgeKind edgeKind;
            try {
                edgeKind = EdgeKind.valueOf(kind == null ? "" : kind.trim().toUpperCase(java.util.Locale.ROOT));
            } catch (IllegalArgumentException e) {
                throw new WorkflowParseException("edges[" + i + "].kind must be success, failure or conditional");
            }
            String expression = textOrNull(edge.get("expression"));
            if (edgeKind == EdgeKind.CONDITIONAL && (expression == null || expression.isBlank())) {
                throw new WorkflowParseException("edges[" + i + "] conditional edge requires an expression");
            }
            if (edgeKind != EdgeKind.CONDITIONAL && expression != null && !expression.isBlank()) {
                throw new WorkflowParseException("edges[" + i + "] expression is only valid for conditional edges");
            }
            out.add(new WorkflowEdge(from, to, edgeKind, expression));
        }
        return out;
    }

    private WorkflowStep parseStep(JsonNode raw, int index, boolean v2) {
        Long agentId = null;
        JsonNode agentIdNode = raw.get("agentId");
        if (agentIdNode != null && !agentIdNode.isNull()) {
            if (agentIdNode.isNumber()) {
                agentId = agentIdNode.asLong();
            } else if (agentIdNode.isTextual()) {
                try {
                    agentId = Long.parseLong(agentIdNode.asText());
                } catch (NumberFormatException e) {
                    throw new WorkflowParseException("steps[" + index + "].agentId must be numeric");
                }
            } else {
                throw new WorkflowParseException("steps[" + index + "].agentId must be numeric");
            }
        }

        Integer timeoutSecs = null;
        JsonNode toNode = raw.get("timeoutSecs");
        if (toNode != null && !toNode.isNull()) {
            if (!toNode.isInt() && !toNode.isLong()) {
                throw new WorkflowParseException("steps[" + index + "].timeoutSecs must be an integer");
            }
            timeoutSecs = toNode.asInt();
        }

        if (!v2 && (raw.has("nodeKind") || raw.has("reworkPolicy"))) {
            throw new WorkflowParseException("steps[" + index + "] nodeKind/reworkPolicy require schemaVersion 2.0");
        }
        StepMode mode = parseMode(raw.get("mode"), index, v2);
        ErrorMode errorMode = parseErrorMode(raw.get("errorMode"), index);
        NodeKind nodeKind = v2 ? parseNodeKind(raw.get("nodeKind"), mode, index) : null;
        ReworkPolicy reworkPolicy = v2 ? parseReworkPolicy(raw.get("reworkPolicy"), index) : null;

        return new WorkflowStep(
                textOrNull(raw.get("name")),
                textOrNull(raw.get("agentName")),
                agentId,
                textOrNull(raw.get("promptTemplate")),
                mode,
                timeoutSecs,
                errorMode,
                textOrNull(raw.get("outputVar")),
                textOrNull(raw.get("outputContentType")),
                textOrNull(raw.get("rejectTo")),
                intOrNull(raw.get("maxAttempts"), index, "maxAttempts"),
                intOrNull(raw.get("maxReworks"), index, "maxReworks"),
                parseArtifactContract(raw.get("artifactContract"), index),
                nodeKind,
                reworkPolicy
        );
    }

    private ArtifactContract parseArtifactContract(JsonNode node, int stepIndex) {
        if (node == null || node.isNull()) {
            return null;
        }
        if (!node.isObject()) {
            throw new WorkflowParseException("steps[" + stepIndex + "].artifactContract must be an object");
        }
        String contentType = textOrNull(node.get("contentType"));
        List<String> requiredFields = parseStringList(node.get("requiredFields"));
        long maxBytes = node.hasNonNull("maxBytes")
                ? longOrNull(node.get("maxBytes"), stepIndex, "artifactContract.maxBytes")
                : 1_048_576L;
        return new ArtifactContract(contentType, requiredFields, maxBytes,
                parseArtifactFiles(node.get("files"), stepIndex));
    }

    private List<ArtifactFileSpec> parseArtifactFiles(JsonNode node, int stepIndex) {
        if (node == null || node.isNull()) {
            return List.of();
        }
        if (!node.isArray()) {
            throw new WorkflowParseException("steps[" + stepIndex + "].artifactContract.files must be an array");
        }
        List<ArtifactFileSpec> files = new ArrayList<>();
        for (int i = 0; i < node.size(); i++) {
            JsonNode item = node.get(i);
            if (!item.isObject()) {
                throw new WorkflowParseException("steps[" + stepIndex + "].artifactContract.files[" + i
                        + "] must be an object");
            }
            String path = textOrNull(item.get("path"));
            if (path == null || path.isBlank()) {
                throw new WorkflowParseException("steps[" + stepIndex + "].artifactContract.files[" + i
                        + "].path must not be blank");
            }
            String contentType = textOrNull(item.get("contentType"));
            if (contentType == null || contentType.isBlank()) {
                contentType = ArtifactFileSpec.inferContentType(path);
            }
            boolean required = true;
            if (item.hasNonNull("required")) {
                JsonNode requiredNode = item.get("required");
                if (!requiredNode.isBoolean()) {
                    throw new WorkflowParseException("steps[" + stepIndex + "].artifactContract.files[" + i
                            + "].required must be a boolean");
                }
                required = requiredNode.asBoolean();
            }
            files.add(new ArtifactFileSpec(path, contentType, required));
        }
        return files;
    }

    private static Integer intOrNull(JsonNode node, int stepIndex, String field) {
        if (node == null || node.isNull()) {
            return null;
        }
        if (!node.isInt() && !node.isLong()) {
            throw new WorkflowParseException("steps[" + stepIndex + "]." + field + " must be an integer");
        }
        return node.asInt();
    }

    private static long longOrNull(JsonNode node, int stepIndex, String field) {
        if (node == null || node.isNull()) {
            return 0L;
        }
        // Run snapshots serialize longs as strings because of the global
        // Long->String Jackson policy for JS clients; accept both here.
        if (node.isTextual()) {
            try {
                return Long.parseLong(node.asText().trim());
            } catch (NumberFormatException e) {
                throw new WorkflowParseException("steps[" + stepIndex + "]." + field + " must be an integer");
            }
        }
        if (!node.isNumber() || !node.canConvertToLong()) {
            throw new WorkflowParseException("steps[" + stepIndex + "]." + field + " must be an integer");
        }
        return node.asLong();
    }

    private static NodeKind parseNodeKind(JsonNode node, StepMode mode, int index) {
        if (node == null || node.isNull()) {
            if (mode instanceof StepMode.Agent) return NodeKind.AGENT;
            if (mode instanceof StepMode.Team) return NodeKind.TEAM;
            if (mode instanceof StepMode.Script) return NodeKind.SCRIPT;
            if (mode instanceof StepMode.Approval) return NodeKind.APPROVAL;
            if (mode instanceof StepMode.Sop) return NodeKind.SOP;
            if (mode instanceof StepMode.Remote) return NodeKind.REMOTE;
            throw new WorkflowParseException("steps[" + index + "] has no v2 node mode");
        }
        try {
            return NodeKind.valueOf(textOrNull(node).trim().toUpperCase(java.util.Locale.ROOT));
        } catch (RuntimeException e) {
            throw new WorkflowParseException("steps[" + index + "].nodeKind is invalid");
        }
    }

    private static ReworkPolicy parseReworkPolicy(JsonNode node, int index) {
        if (node == null || node.isNull()) return null;
        try {
            return ReworkPolicy.valueOf(textOrNull(node).trim().toUpperCase(java.util.Locale.ROOT));
        } catch (RuntimeException e) {
            throw new WorkflowParseException("steps[" + index + "].reworkPolicy must be targeted_fix or full_redo");
        }
    }

    private StepMode parseMode(JsonNode raw, int stepIndex, boolean v2) {
        if (raw == null || raw.isNull()) {
            throw new WorkflowParseException("steps[" + stepIndex + "].mode is required");
        }
        if (!raw.isObject()) {
            throw new WorkflowParseException("steps[" + stepIndex + "].mode must be a JSON object");
        }
        String type = textOrNull(raw.get("type"));
        if (type == null || type.isBlank()) {
            throw new WorkflowParseException("steps[" + stepIndex + "].mode.type is required");
        }
        return switch (type) {
            case "sequential" -> new StepMode.Sequential();
            case "fan_out" -> new StepMode.FanOut();
            case "collect" -> new StepMode.Collect();
            case "conditional" -> new StepMode.Conditional(textOrNull(raw.get("expression")));
            case "await_approval" -> new StepMode.AwaitApproval(
                    textOrNull(raw.get("approvalKind")),
                    parseStringList(raw.get("approverChannels")),
                    textOrNull(raw.get("approvalMessage")),
                    raw.has("timeoutSecs") && raw.get("timeoutSecs").isInt() ? raw.get("timeoutSecs").asInt() : null
            );
            case "dispatch_channel" -> new StepMode.DispatchChannel(
                    parseStringList(raw.get("channels")),
                    parseStringMap(raw.get("targets")),
                    textOrNull(raw.get("content"))
            );
            case "write_memory" -> new StepMode.WriteMemory(
                    textOrNull(raw.get("employeeId")),
                    textOrNull(raw.get("file")),
                    textOrNull(raw.get("mergeStrategy")),
                    textOrNull(raw.get("content"))
            );
            case "agent" -> {
                if (!v2) throw new WorkflowParseException("mode 'agent' requires schemaVersion 2.0");
                yield new StepMode.Agent();
            }
            case "team" -> {
                if (!v2) throw new WorkflowParseException("mode 'team' requires schemaVersion 2.0");
                yield new StepMode.Team(modeLongOrNull(raw.get("teamId"), stepIndex, "mode.teamId"));
            }
            case "script" -> {
                if (!v2) throw new WorkflowParseException("mode 'script' requires schemaVersion 2.0");
                yield new StepMode.Script(textOrNull(raw.get("command")));
            }
            case "approval" -> {
                if (!v2) throw new WorkflowParseException("mode 'approval' requires schemaVersion 2.0");
                yield new StepMode.Approval(
                        textOrNull(raw.get("approvalKind")),
                        parseStringList(raw.get("approverChannels")),
                        textOrNull(raw.get("approvalMessage")),
                        raw.has("timeoutSecs") && raw.get("timeoutSecs").isInt() ? raw.get("timeoutSecs").asInt() : null
                );
            }
            case "sop" -> {
                if (!v2) throw new WorkflowParseException("mode 'sop' requires schemaVersion 2.0");
                yield new StepMode.Sop(textOrNull(raw.get("sopCode")));
            }
            case "remote" -> {
                if (!v2) throw new WorkflowParseException("mode 'remote' requires schemaVersion 2.0");
                yield new StepMode.Remote(textOrNull(raw.get("command")),
                        intOrNull(raw.get("timeoutSecs"), stepIndex, "mode.timeoutSecs"));
            }
            default -> throw new WorkflowParseException(
                    "steps[" + stepIndex + "].mode.type '" + type
                            + "' is not supported in v0 (loop / invoke_skill are deferred)");
        };
    }

    private static Long modeLongOrNull(JsonNode node, int stepIndex, String field) {
        if (node == null || node.isNull()) return null;
        if (node.isNumber() && node.canConvertToLong()) return node.asLong();
        if (node.isTextual()) {
            try {
                return Long.parseLong(node.asText());
            } catch (NumberFormatException ignored) {
                throw new WorkflowParseException("steps[" + stepIndex + "]." + field + " must be numeric");
            }
        }
        throw new WorkflowParseException("steps[" + stepIndex + "]." + field + " must be numeric");
    }

    private ErrorMode parseErrorMode(JsonNode raw, int stepIndex) {
        if (raw == null || raw.isNull()) {
            return null;
        }
        if (!raw.isObject()) {
            throw new WorkflowParseException("steps[" + stepIndex + "].errorMode must be a JSON object");
        }
        String type = textOrNull(raw.get("type"));
        if (type == null) {
            throw new WorkflowParseException("steps[" + stepIndex + "].errorMode.type is required");
        }
        return switch (type) {
            case "fail" -> new ErrorMode.Fail();
            case "skip" -> new ErrorMode.Skip();
            case "retry" -> {
                JsonNode mr = raw.get("maxRetries");
                int max = (mr != null && mr.isInt()) ? mr.asInt() : 1;
                yield new ErrorMode.Retry(max);
            }
            default -> throw new WorkflowParseException(
                    "steps[" + stepIndex + "].errorMode.type '" + type + "' is unknown");
        };
    }

    private static String textOrNull(JsonNode node) {
        if (node == null || node.isNull()) {
            return null;
        }
        return node.isTextual() ? node.asText() : node.asText(null);
    }

    private static List<String> parseStringList(JsonNode node) {
        if (node == null || node.isNull()) {
            return List.of();
        }
        if (!node.isArray()) {
            throw new WorkflowParseException("expected JSON array, got " + node.getNodeType());
        }
        List<String> out = new ArrayList<>(node.size());
        for (int i = 0; i < node.size(); i++) {
            JsonNode v = node.get(i);
            if (v == null || v.isNull()) {
                continue;
            }
            out.add(v.asText());
        }
        return out;
    }

    private static Map<String, String> parseStringMap(JsonNode node) {
        if (node == null || node.isNull()) {
            return Map.of();
        }
        if (!node.isObject()) {
            throw new WorkflowParseException("expected JSON object, got " + node.getNodeType());
        }
        Map<String, String> out = new HashMap<>();
        Iterator<Map.Entry<String, JsonNode>> it = node.fields();
        while (it.hasNext()) {
            Map.Entry<String, JsonNode> e = it.next();
            JsonNode v = e.getValue();
            out.put(e.getKey(), v == null || v.isNull() ? null : v.asText());
        }
        return out;
    }
}
