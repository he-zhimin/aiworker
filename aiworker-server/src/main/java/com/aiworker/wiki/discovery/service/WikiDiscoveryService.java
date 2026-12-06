package com.aiworker.wiki.discovery.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.core.type.TypeReference;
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
import org.springframework.transaction.annotation.Transactional;
import com.aiworker.agent.prompt.PromptLoader;
import com.aiworker.exception.aiworkerException;
import com.aiworker.llm.chatmodel.ProviderChatModelFactory;
import com.aiworker.llm.model.ModelConfigEntity;
import com.aiworker.llm.service.ModelConfigService;
import com.aiworker.sop.dto.SopGraph;
import com.aiworker.sop.dto.SopValidationResult;
import com.aiworker.sop.service.SopService;
import com.aiworker.tool.model.ToolEntity;
import com.aiworker.tool.repository.ToolMapper;
import com.aiworker.wiki.WikiProperties;
import com.aiworker.wiki.discovery.dto.DiscoverySourceRef;
import com.aiworker.wiki.discovery.dto.DiscoverySuggestionView;
import com.aiworker.wiki.discovery.model.WikiDiscoverySuggestionEntity;
import com.aiworker.wiki.discovery.repository.WikiDiscoverySuggestionMapper;
import com.aiworker.wiki.model.WikiKnowledgeBaseEntity;
import com.aiworker.wiki.model.WikiRawMaterialEntity;
import com.aiworker.wiki.service.WikiKnowledgeBaseService;
import com.aiworker.wiki.service.WikiRawMaterialService;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import com.aiworker.workspace.core.config.WorkspaceDefaults;

/**
 * Discovers SOP/tool/warning drafts from a raw material and persists them as
 * reviewable suggestions.
 *
 * <p>Nothing is auto-published: a human confirms each suggestion, at which
 * point an SOP draft or a disabled tool row is created.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class WikiDiscoveryService {

    private static final int MAX_CONTENT_CHARS = 30_000;
    private static final RetryTemplate NO_RETRY = RetryTemplate.builder().maxAttempts(1).build();

    private final WikiDiscoverySuggestionMapper suggestionMapper;
    private final WikiRawMaterialService rawService;
    private final WikiKnowledgeBaseService kbService;
    private final WikiProperties properties;
    private final ModelConfigService modelConfigService;
    private final ProviderChatModelFactory chatModelFactory;
    private final SopService sopService;
    private final ToolMapper toolMapper;
    private final ObjectMapper objectMapper;

    public List<DiscoverySuggestionView> list(Long kbId, String status) {
        LambdaQueryWrapper<WikiDiscoverySuggestionEntity> wrapper =
                new LambdaQueryWrapper<WikiDiscoverySuggestionEntity>()
                        .eq(WikiDiscoverySuggestionEntity::getKbId, kbId)
                        .orderByDesc(WikiDiscoverySuggestionEntity::getCreateTime);
        if (status != null && !status.isBlank()) {
            wrapper.eq(WikiDiscoverySuggestionEntity::getStatus, status);
        }
        return suggestionMapper.selectList(wrapper).stream().map(this::view).toList();
    }

    /**
     * Scan one raw material (or the most recent completed one when
     * {@code rawId} is null). Returns the number of persisted suggestions.
     */
    @Transactional
    public int scan(Long kbId, Long rawId) {
        WikiKnowledgeBaseEntity kb = kbService.getById(kbId);
        if (kb == null) {
            throw new aiworkerException(404, "Knowledge base not found");
        }
        WikiRawMaterialEntity raw = resolveRaw(kbId, rawId);
        if (raw == null) {
            throw new aiworkerException(400, "没有可扫描的原始材料");
        }
        String text = rawService.getTextContent(raw);
        if (text == null || text.isBlank()) {
            return 0;
        }
        if (text.length() > MAX_CONTENT_CHARS) {
            text = text.substring(0, MAX_CONTENT_CHARS);
        }

        String rawJson = callLlm(raw.getTitle(), text);
        return persistDiscoveries(kb, raw, rawJson);
    }

    /**
     * Parse and validate a discovery JSON document, persisting valid entries.
     * Package-private so the LLM call can be stubbed out in tests.
     */
    int persistDiscoveries(WikiKnowledgeBaseEntity kb, WikiRawMaterialEntity raw, String rawJson) {
        if (rawJson == null || rawJson.isBlank()) {
            return 0;
        }
        Long kbId = kb.getId();
        JsonNode root;
        try {
            root = objectMapper.readTree(rawJson);
        } catch (Exception e) {
            log.warn("[Discovery] LLM returned invalid JSON: {}", e.getMessage());
            return 0;
        }
        JsonNode discoveries = root.get("discoveries");
        if (discoveries == null || !discoveries.isArray()) {
            return 0;
        }

        int max = Math.max(1, properties.getDiscovery().getMaxSuggestionsPerScan());
        int created = 0;
        for (JsonNode item : discoveries) {
            if (created >= max) {
                break;
            }
            String type = normalizeType(textOf(item.get("type")));
            if (type == null) {
                continue;
            }
            String title = textOf(item.get("title"));
            if (title == null || title.isBlank()) {
                continue;
            }
            JsonNode payload = item.get("payload");
            if (!isValidPayload(type, payload)) {
                continue;
            }
            if (exists(kbId, raw.getId(), type, title)) {
                continue;
            }
            WikiDiscoverySuggestionEntity entity = new WikiDiscoverySuggestionEntity();
            entity.setWorkspaceId(WorkspaceDefaults.orDefault(kb.getWorkspaceId()));
            entity.setKbId(kbId);
            entity.setRawId(raw.getId());
            entity.setSuggestionType(type);
            entity.setTitle(title.length() > 250 ? title.substring(0, 250) : title);
            entity.setStatus("pending");
            entity.setPayloadJson(writeJson(payload));
            entity.setSourceRefsJson(writeJson(item.get("source_refs")));
            entity.setReason(textOf(item.get("reason")));
            suggestionMapper.insert(entity);
            created++;
        }
        log.info("[Discovery] kb={} raw={} created {} suggestion(s)", kbId, raw.getId(), created);
        return created;
    }

    @Transactional
    public Map<String, Object> confirm(Long id, Long workspaceId) {
        WikiDiscoverySuggestionEntity entity = require(id, workspaceId);
        if (!"pending".equals(entity.getStatus())) {
            throw new aiworkerException(400, "只有待处理建议可以确认");
        }
        Map<String, Object> payload = readMap(entity.getPayloadJson());
        Map<String, Object> result = new LinkedHashMap<>();
        switch (entity.getSuggestionType()) {
            case "sop" -> {
                SopGraph graph = objectMapper.convertValue(payload.get("graph"), SopGraph.class);
                SopValidationResult validation = sopService.validate(graph);
                if (!validation.valid()) {
                    throw new aiworkerException(400, "SOP 草稿校验失败: "
                            + String.join("; ", validation.errors()));
                }
                String name = String.valueOf(payload.getOrDefault("name", entity.getTitle()));
                String description = payload.get("description") == null
                        ? entity.getReason() : String.valueOf(payload.get("description"));
                List<String> triggers = stringList(payload.get("trigger_intents"));
                var sop = sopService.createDraft(entity.getWorkspaceId(), null, name, description,
                        graph, triggers, null);
                result.put("sopId", String.valueOf(sop.getId()));
                result.put("kind", "sop");
            }
            case "tool" -> {
                Long toolId = createToolDraft(payload, entity);
                result.put("toolId", toolId == null ? null : String.valueOf(toolId));
                result.put("kind", "tool");
            }
            default -> result.put("kind", "warning");
        }
        entity.setStatus("confirmed");
        suggestionMapper.updateById(entity);
        result.put("status", "confirmed");
        return result;
    }

    @Transactional
    public void reject(Long id, Long workspaceId) {
        WikiDiscoverySuggestionEntity entity = require(id, workspaceId);
        if (!"pending".equals(entity.getStatus())) {
            throw new aiworkerException(400, "只有待处理建议可以拒绝");
        }
        entity.setStatus("rejected");
        suggestionMapper.updateById(entity);
    }

    private Long createToolDraft(Map<String, Object> payload, WikiDiscoverySuggestionEntity entity) {
        String name = String.valueOf(payload.getOrDefault("name", "")).trim();
        if (name.isEmpty()) {
            throw new aiworkerException(400, "工具草稿缺少 name");
        }
        ToolEntity existing = toolMapper.selectOne(new LambdaQueryWrapper<ToolEntity>()
                .eq(ToolEntity::getName, name)
                .last("LIMIT 1"));
        if (existing != null) {
            return existing.getId();
        }
        ToolEntity tool = new ToolEntity();
        tool.setName(name.length() > 100 ? name.substring(0, 100) : name);
        tool.setDisplayName(String.valueOf(payload.getOrDefault("display_name", entity.getTitle())));
        tool.setDescription(String.valueOf(payload.getOrDefault("description", entity.getReason())));
        tool.setToolType("http");
        tool.setParamsSchema(writeJson(payload));
        tool.setEnabled(false);
        tool.setBuiltin(false);
        toolMapper.insert(tool);
        return tool.getId();
    }

    private WikiDiscoverySuggestionEntity require(Long id, Long workspaceId) {
        WikiDiscoverySuggestionEntity entity = suggestionMapper.selectById(id);
        if (entity == null) {
            throw new aiworkerException(404, "建议不存在");
        }
        long ws = WorkspaceDefaults.orDefault(workspaceId);
        if (entity.getWorkspaceId() != null && !entity.getWorkspaceId().equals(ws)) {
            throw new aiworkerException("err.common.wrong_workspace", 403, "资源不属于当前工作区");
        }
        return entity;
    }

    private boolean isValidPayload(String type, JsonNode payload) {
        if (payload == null || !payload.isObject()) {
            return false;
        }
        if ("sop".equals(type)) {
            JsonNode graphNode = payload.get("graph");
            if (graphNode == null || !graphNode.isObject()) {
                return false;
            }
            try {
                SopGraph graph = objectMapper.convertValue(graphNode, SopGraph.class);
                return sopService.validate(graph).valid();
            } catch (Exception e) {
                return false;
            }
        }
        if ("tool".equals(type)) {
            String name = textOf(payload.get("name"));
            String url = textOf(payload.get("url"));
            return name != null && !name.isBlank() && url != null && !url.isBlank();
        }
        return true;
    }

    private String normalizeType(String value) {
        if (value == null) {
            return null;
        }
        String type = value.trim().toLowerCase(Locale.ROOT);
        if ("skill".equals(type)) {
            type = "sop";
        }
        return switch (type) {
            case "sop", "tool", "warning" -> type;
            default -> null;
        };
    }

    private WikiRawMaterialEntity resolveRaw(Long kbId, Long rawId) {
        if (rawId != null) {
            return rawService.getById(rawId);
        }
        return rawService.listByKbId(kbId).stream()
                .filter(raw -> "completed".equals(raw.getProcessingStatus()))
                .max(Comparator.comparing(WikiRawMaterialEntity::getUpdateTime,
                        Comparator.nullsLast(Comparator.naturalOrder())))
                .orElse(null);
    }

    private boolean exists(Long kbId, Long rawId, String type, String title) {
        Long count = suggestionMapper.selectCount(new LambdaQueryWrapper<WikiDiscoverySuggestionEntity>()
                .eq(WikiDiscoverySuggestionEntity::getKbId, kbId)
                .eq(WikiDiscoverySuggestionEntity::getRawId, rawId)
                .eq(WikiDiscoverySuggestionEntity::getSuggestionType, type)
                .eq(WikiDiscoverySuggestionEntity::getTitle, title)
                .eq(WikiDiscoverySuggestionEntity::getStatus, "pending"));
        return count != null && count > 0;
    }

    private String callLlm(String title, String content) {
        ModelConfigEntity model = resolveModel();
        if (model == null) {
            log.warn("[Discovery] No model configured; skipping scan");
            return null;
        }
        try {
            String system = PromptLoader.loadPrompt("wiki/discovery-system");
            String template = PromptLoader.loadPrompt("wiki/discovery-user");
            String user = template
                    .replace("{title}", title == null ? "" : title)
                    .replace("{content}", content);
            ChatModel chatModel = chatModelFactory.buildFor(model, NO_RETRY);
            ChatResponse response = chatModel.call(new Prompt(List.of(
                    new SystemMessage(system), new UserMessage(user))));
            if (response == null || response.getResult() == null
                    || response.getResult().getOutput() == null) {
                return null;
            }
            return stripFences(response.getResult().getOutput().getText());
        } catch (Exception e) {
            log.warn("[Discovery] LLM call failed: {}", e.getMessage());
            return null;
        }
    }

    private ModelConfigEntity resolveModel() {
        try {
            String modelId = properties.getDiscovery().getModelId();
            if (modelId != null && !modelId.isBlank()) {
                return modelConfigService.getModel(Long.parseLong(modelId.trim()));
            }
        } catch (Exception e) {
            log.warn("[Discovery] Invalid discovery modelId, using default: {}", e.getMessage());
        }
        return modelConfigService.getDefaultModel();
    }

    private DiscoverySuggestionView view(WikiDiscoverySuggestionEntity entity) {
        List<DiscoverySourceRef> refs = new ArrayList<>();
        try {
            if (entity.getSourceRefsJson() != null && !entity.getSourceRefsJson().isBlank()) {
                List<Map<String, Object>> raw = objectMapper.readValue(entity.getSourceRefsJson(),
                        new TypeReference<List<Map<String, Object>>>() {
                        });
                for (Map<String, Object> item : raw) {
                    Object rawId = item.get("raw_id");
                    Long id = rawId instanceof Number n ? n.longValue() : null;
                    refs.add(new DiscoverySourceRef(id,
                            item.get("excerpt") == null ? null : String.valueOf(item.get("excerpt"))));
                }
            }
        } catch (Exception ignored) {
            // malformed evidence should not hide the suggestion
        }
        return new DiscoverySuggestionView(
                String.valueOf(entity.getId()),
                entity.getRawId() == null ? null : String.valueOf(entity.getRawId()),
                entity.getSuggestionType(),
                entity.getTitle(),
                entity.getStatus(),
                entity.getReason(),
                readMap(entity.getPayloadJson()),
                refs,
                entity.getCreateTime() == null ? null : entity.getCreateTime().toString());
    }

    private Map<String, Object> readMap(String json) {
        if (json == null || json.isBlank()) {
            return Map.of();
        }
        try {
            Map<String, Object> map = objectMapper.readValue(json,
                    new TypeReference<LinkedHashMap<String, Object>>() {
                    });
            return map == null ? Map.of() : map;
        } catch (Exception e) {
            return Map.of();
        }
    }

    private List<String> stringList(Object value) {
        List<String> result = new ArrayList<>();
        if (value instanceof List<?> list) {
            for (Object item : list) {
                if (item != null) {
                    result.add(String.valueOf(item));
                }
            }
        }
        return result;
    }

    private String writeJson(Object value) {
        if (value == null || (value instanceof JsonNode node && node.isNull())) {
            return null;
        }
        try {
            return objectMapper.writeValueAsString(value);
        } catch (Exception e) {
            return null;
        }
    }

    private String textOf(JsonNode node) {
        return node == null || node.isNull() ? null : node.asText();
    }

    private String stripFences(String text) {
        if (text == null) {
            return null;
        }
        String value = text.strip();
        if (value.startsWith("```")) {
            int firstNewline = value.indexOf('\n');
            if (firstNewline > 0) {
                value = value.substring(firstNewline + 1);
            }
        }
        if (value.endsWith("```")) {
            value = value.substring(0, value.length() - 3).strip();
        }
        return value;
    }
}