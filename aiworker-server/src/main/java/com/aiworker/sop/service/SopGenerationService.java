package com.aiworker.sop.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.retry.support.RetryTemplate;
import org.springframework.stereotype.Service;
import com.aiworker.agent.prompt.PromptLoader;
import com.aiworker.llm.chatmodel.ProviderChatModelFactory;
import com.aiworker.llm.model.ModelConfigEntity;
import com.aiworker.llm.service.ModelConfigService;
import com.aiworker.sop.SopProperties;
import com.aiworker.sop.dto.SopDraftResponse;
import com.aiworker.sop.dto.SopEdge;
import com.aiworker.sop.dto.SopGenerateRequest;
import com.aiworker.sop.dto.SopGraph;
import com.aiworker.sop.dto.SopNode;
import com.aiworker.sop.dto.SopValidationResult;
import com.aiworker.tool.ToolRegistry;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/**
 * Turns a natural-language business description into a reviewable SOP draft.
 *
 * <p>This is the "write it once" entry point: the generated graph is returned
 * to the editor (not persisted), so the operator edits and publishes instead
 * of authoring nodes from scratch. When the model is unavailable the service
 * returns a minimal three-node draft with a warning, mirroring StaffDeck's
 * fallback behaviour.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SopGenerationService {

    private static final RetryTemplate NO_RETRY = RetryTemplate.builder().maxAttempts(1).build();
    private static final int MAX_TOOL_NAMES = 40;

    private final SopProperties properties;
    private final ModelConfigService modelConfigService;
    private final ProviderChatModelFactory chatModelFactory;
    private final SopGraphValidator validator;
    private final ToolRegistry toolRegistry;
    private final ObjectMapper objectMapper;

    public SopDraftResponse generate(SopGenerateRequest request) {
        String name = firstNonBlank(request.name(),
                truncate(firstLine(request.description()), 60), "未命名流程");
        String description = firstNonBlank(request.description(), "");
        String content = truncate(request.content(), maxContentChars());

        ModelConfigEntity model = resolveModel();
        if (model == null) {
            return fallback(name, description, List.of("没有可用的默认模型，已生成基础草稿。"));
        }
        try {
            String system = PromptLoader.loadPrompt("sop/distill-system")
                    .replace("{tools}", renderTools());
            String user = PromptLoader.loadPrompt("sop/distill-user")
                    .replace("{name}", name)
                    .replace("{description}", description)
                    .replace("{content}", content);
            String raw = callModel(model, system, user);
            return parseDraft(raw, name, description);
        } catch (Exception e) {
            log.warn("[SOP] Generation failed, returning fallback draft: {}", e.getMessage());
            return fallback(name, description,
                    List.of("模型生成失败或超时，已生成基础草稿：" + e.getMessage()));
        }
    }

    /**
     * Targeted rewrite of an existing SOP. Returns the current graph unchanged
     * when the model is unavailable, so the editor never loses work.
     */
    public SopDraftResponse rewrite(SopGraph current, String name, String description,
                                    List<String> triggers, String instruction) {
        if (current == null) {
            return fallback(name, description, List.of("没有可改写的 SOP 图"));
        }
        if (instruction == null || instruction.isBlank()) {
            SopValidationResult validation = validator.validate(current);
            return new SopDraftResponse(name, description, triggers,
                    current, validation, List.of("修改指令为空，未做修改"), true);
        }
        ModelConfigEntity model = resolveModel();
        if (model == null) {
            SopValidationResult validation = validator.validate(current);
            return new SopDraftResponse(name, description, triggers,
                    current, validation, List.of("没有可用的默认模型，未做修改"), true);
        }
        try {
            String system = PromptLoader.loadPrompt("sop/rewrite-system")
                    .replace("{tools}", renderTools());
            String user = PromptLoader.loadPrompt("sop/rewrite-user")
                    .replace("{name}", name == null ? "" : name)
                    .replace("{description}", description == null ? "" : description)
                    .replace("{triggers}", String.join(", ", triggers == null ? List.of() : triggers))
                    .replace("{graph}", objectMapper.writeValueAsString(current))
                    .replace("{instruction}", instruction);
            String raw = callModel(model, system, user);
            return parseDraft(raw, name, description);
        } catch (Exception e) {
            log.warn("[SOP] Rewrite failed, keeping current graph: {}", e.getMessage());
            SopValidationResult validation = validator.validate(current);
            return new SopDraftResponse(name, description, triggers,
                    current, validation,
                    List.of("模型改写失败或超时，未修改原流程：" + e.getMessage()), true);
        }
    }

    private String callModel(ModelConfigEntity model, String system, String user) {
        ChatModel chatModel = chatModelFactory.buildFor(model, NO_RETRY);
        int timeout = Math.max(5, properties.getGeneration().getTimeoutSeconds());
        CompletableFuture<String> future = CompletableFuture.supplyAsync(() -> {
            ChatResponse response = chatModel.call(new Prompt(List.of(
                    new SystemMessage(system), new UserMessage(user))));
            if (response == null || response.getResult() == null
                    || response.getResult().getOutput() == null) {
                throw new IllegalStateException("empty model response");
            }
            return response.getResult().getOutput().getText();
        });
        try {
            return future.get(timeout, TimeUnit.SECONDS);
        } catch (Exception e) {
            future.cancel(true);
            throw new IllegalStateException("model timeout/call failed", e);
        }
    }

    SopDraftResponse parseDraft(String raw, String fallbackName, String fallbackDescription) throws Exception {
        String text = stripFences(raw);
        JsonNode root = objectMapper.readTree(text);
        JsonNode graphNode = root.get("graph");
        if (graphNode == null || !graphNode.isObject()) {
            throw new IllegalArgumentException("response has no graph object");
        }
        SopGraph graph = objectMapper.convertValue(graphNode, SopGraph.class);
        SopValidationResult validation = validator.validate(graph);
        List<String> warnings = new ArrayList<>();
        if (root.has("warnings") && root.get("warnings").isArray()) {
            for (JsonNode item : root.get("warnings")) {
                warnings.add(item.asText());
            }
        }
        if (!validation.valid()) {
            warnings.add("生成结果未通过结构校验，请修正后再发布。");
        }
        String name = textOr(root, "name", fallbackName);
        String description = textOr(root, "description", fallbackDescription);
        List<String> triggers = new ArrayList<>();
        if (root.has("trigger_intents") && root.get("trigger_intents").isArray()) {
            for (JsonNode item : root.get("trigger_intents")) {
                if (item.isTextual() && !item.asText().isBlank()) {
                    triggers.add(item.asText().trim());
                }
            }
        }
        if (triggers.isEmpty()) {
            triggers.add(name);
        }
        return new SopDraftResponse(name, description, triggers, graph, validation, warnings, false);
    }

    public SopDraftResponse fallback(String name, String description, List<String> warnings) {
        SopGraph graph = new SopGraph();
        graph.setStartNodeId("collect");
        graph.setTerminalNodeIds(List.of("done"));

        SopNode collect = new SopNode();
        collect.setNodeId("collect");
        collect.setType("collect_info");
        collect.setName("收集办理信息");
        collect.setInstruction("向用户收集办理该业务所需的关键信息和对象标识；缺失时逐项追问。");
        collect.setExpectedInfo(List.of("user_request", "object_id"));
        collect.setAllowedActions(List.of("ask_user", "advance"));

        SopNode confirm = new SopNode();
        confirm.setNodeId("confirm");
        confirm.setType("collect_info");
        confirm.setName("确认办理信息");
        confirm.setInstruction("向用户复述已收集的关键信息，确认无误后进入办理。");
        confirm.setExpectedInfo(List.of("confirmation"));
        confirm.setAllowedActions(List.of("ask_user", "advance"));

        SopNode done = new SopNode();
        done.setNodeId("done");
        done.setType("terminal");
        done.setName("反馈结果");
        done.setInstruction("向用户反馈办理结果；无法自动完成时转人工。");
        done.setAllowedActions(List.of("reply", "handoff_human"));

        graph.setNodes(List.of(collect, confirm, done));
        SopEdge e1 = new SopEdge();
        e1.setFrom("collect");
        e1.setTo("confirm");
        e1.setCondition("关键信息已收集");
        SopEdge e2 = new SopEdge();
        e2.setFrom("confirm");
        e2.setTo("done");
        e2.setCondition("确认无误");
        graph.setEdges(List.of(e1, e2));

        SopValidationResult validation = validator.validate(graph);
        return new SopDraftResponse(name,
                firstNonBlank(description, "由描述生成的基础 SOP 草稿"),
                List.of(name), graph, validation,
                warnings == null ? List.of() : warnings, true);
    }

    private ModelConfigEntity resolveModel() {
        try {
            String modelId = properties.getGeneration().getModelId();
            if (modelId != null && !modelId.isBlank()) {
                return modelConfigService.getModel(Long.parseLong(modelId.trim()));
            }
        } catch (Exception e) {
            log.warn("[SOP] Invalid generation modelId, using default: {}", e.getMessage());
        }
        return modelConfigService.getDefaultModel();
    }

    private String renderTools() {
        try {
            Set<String> names = new LinkedHashSet<>(toolRegistry.availableFunctionNames());
            List<String> sorted = names.stream().sorted().limit(MAX_TOOL_NAMES).toList();
            return sorted.isEmpty() ? "（无）" : String.join(", ", sorted);
        } catch (Exception e) {
            return "（无法读取工具列表）";
        }
    }

    private int maxContentChars() {
        int configured = properties.getGeneration().getMaxContentChars();
        return configured > 0 ? configured : 12000;
    }

    private static String stripFences(String text) {
        if (text == null) {
            return "";
        }
        String value = text.strip();
        if (value.startsWith("```")) {
            int newline = value.indexOf('\n');
            if (newline > 0) {
                value = value.substring(newline + 1);
            }
        }
        if (value.endsWith("```")) {
            value = value.substring(0, value.length() - 3).strip();
        }
        return value;
    }

    private static String textOr(JsonNode root, String field, String fallback) {
        JsonNode node = root.get(field);
        return node == null || node.isNull() || node.asText().isBlank() ? fallback : node.asText();
    }

    private static String firstLine(String value) {
        if (value == null) {
            return "";
        }
        int newline = value.indexOf('\n');
        return (newline >= 0 ? value.substring(0, newline) : value).strip();
    }

    private static String truncate(String value, int max) {
        if (value == null) {
            return "";
        }
        String text = value.strip();
        return text.length() <= max ? text : text.substring(0, max);
    }

    private static String firstNonBlank(String... values) {
        if (values != null) {
            for (String value : values) {
                if (value != null && !value.isBlank()) {
                    return value;
                }
            }
        }
        return "";
    }
}