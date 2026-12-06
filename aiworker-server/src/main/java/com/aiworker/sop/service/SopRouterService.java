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
import com.aiworker.sop.model.SopEntity;
import com.aiworker.workspace.conversation.ConversationService;
import com.aiworker.workspace.core.config.WorkspaceDefaults;
import com.aiworker.workspace.conversation.model.ConversationEntity;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Decides whether an idle conversation should enter a published SOP.
 *
 * <p>Lexical matching runs first because it is free and deterministic. When it
 * is inconclusive, an LLM tie-break over the bounded candidate list makes the
 * semantic call. Any failure leaves the conversation SOP-free (fail-open) —
 * the normal ReAct loop still handles the request.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SopRouterService {

    private static final Pattern TOKEN = Pattern.compile("[A-Za-z0-9_.:/-]{2,}|[\\u4e00-\\u9fff]{2,}");
    private static final RetryTemplate NO_RETRY = RetryTemplate.builder().maxAttempts(1).build();

    private final SopService sopService;
    private final SopStateService stateService;
    private final SopProperties properties;
    private final ConversationService conversationService;
    private final ModelConfigService modelConfigService;
    private final ProviderChatModelFactory chatModelFactory;
    private final ObjectMapper objectMapper;

    /** Optional per-agent branch resolver. Absent in minimal unit-test setups. */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private SopBranchService sopBranchService;

    /** @return the activated SOP, or null when no SOP applies. */
    public SopEntity routeIfIdle(String conversationId, Long agentId, String userMessage) {
        if (!properties.getRouter().getEnabled()
                || conversationId == null || conversationId.isBlank()
                || userMessage == null || userMessage.isBlank()) {
            return null;
        }
        if (stateService.activeState(conversationId) != null) {
            return null;
        }

        ConversationEntity conversation = conversationService.findByConversationId(conversationId);
        Long workspaceId = conversation != null && conversation.getWorkspaceId() != null
                ? conversation.getWorkspaceId() : WorkspaceDefaults.id();
        Long effectiveAgentId = agentId != null ? agentId
                : (conversation != null ? conversation.getAgentId() : null);

        List<SopEntity> candidates = sopBranchService != null
                ? sopBranchService.listEffectivePublished(workspaceId, effectiveAgentId)
                        .stream().map(SopBranchService.EffectiveSop::sop).toList()
                : sopService.listPublishedForAgent(workspaceId, effectiveAgentId);
        if (candidates.isEmpty()) {
            return null;
        }
        int max = Math.max(1, properties.getRouter().getMaxCandidates());
        if (candidates.size() > max) {
            candidates = candidates.subList(0, max);
        }

        List<Scored> scored = new ArrayList<>();
        for (SopEntity sop : candidates) {
            scored.add(new Scored(sop, lexicalScore(userMessage, sop)));
        }
        scored.sort((a, b) -> Double.compare(b.score, a.score));

        Scored best = scored.get(0);
        double threshold = properties.getRouter().getLexicalThreshold();
        if (best.score >= threshold) {
            return activate(conversationId, workspaceId, effectiveAgentId, best.sop);
        }
        // No lexical signal at all means the message is unrelated to every
        // published SOP. Skip the LLM tie-break: it would add latency and can
        // block the turn on a slow provider without improving routing.
        if (best.score <= 0 || !properties.getRouter().getLlmEnabled()) {
            return null;
        }
        SopEntity picked = llmPick(userMessage, candidates);
        return picked == null ? null
                : activate(conversationId, workspaceId, effectiveAgentId, picked);
    }

    private SopEntity activate(String conversationId, Long workspaceId, Long agentId, SopEntity sop) {
        Long branchId = sopBranchService == null
                ? null : sopBranchService.resolveBranchId(agentId, sop.getId());
        stateService.activate(conversationId, workspaceId, sop, branchId);
        log.info("[SOP] Router activated sop={} conversation={} branch={}",
                sop.getId(), conversationId, branchId);
        return sop;
    }

    private double lexicalScore(String message, SopEntity sop) {
        StringBuilder haystack = new StringBuilder();
        haystack.append(sop.getName() == null ? "" : sop.getName()).append(' ')
                .append(sop.getDescription() == null ? "" : sop.getDescription()).append(' ');
        for (String trigger : sopService.parseTriggers(sop)) {
            haystack.append(trigger).append(' ');
        }
        String text = haystack.toString().toLowerCase(Locale.ROOT);
        double score = 0;
        for (String token : tokens(message)) {
            if (text.contains(token)) {
                score += Math.min(token.length(), 8);
            }
        }
        if (!text.isEmpty() && text.contains(message.toLowerCase(Locale.ROOT))) {
            score += 10;
        }
        return score;
    }

    private Set<String> tokens(String message) {
        Set<String> tokens = new java.util.LinkedHashSet<>();
        Matcher matcher = TOKEN.matcher(message);
        while (matcher.find()) {
            String token = matcher.group().toLowerCase(Locale.ROOT);
            tokens.add(token);
            if (token.matches("[\\u4e00-\\u9fff]{3,}")) {
                for (int i = 0; i + 2 <= token.length(); i++) {
                    tokens.add(token.substring(i, i + 2));
                }
            }
            if (tokens.size() >= 48) {
                break;
            }
        }
        return tokens;
    }

    private SopEntity llmPick(String message, List<SopEntity> candidates) {
        ModelConfigEntity model = resolveModel();
        if (model == null) {
            return null;
        }
        try {
            String system = PromptLoader.loadPrompt("sop/router-system");
            String template = PromptLoader.loadPrompt("sop/router-user");
            String user = template
                    .replace("{sops}", renderCandidates(candidates))
                    .replace("{message}", message);
            ChatModel chatModel = chatModelFactory.buildFor(model, NO_RETRY);
            ChatResponse response = chatModel.call(new Prompt(List.of(
                    new SystemMessage(system), new UserMessage(user))));
            if (response == null || response.getResult() == null
                    || response.getResult().getOutput() == null) {
                return null;
            }
            String raw = stripFences(response.getResult().getOutput().getText());
            if (raw == null || raw.isBlank()) {
                return null;
            }
            JsonNode root = objectMapper.readTree(raw);
            JsonNode idNode = root.get("sopId");
            if (idNode == null || idNode.isNull()) {
                return null;
            }
            long id;
            if (idNode.isNumber()) {
                id = idNode.asLong();
            } else {
                id = Long.parseLong(idNode.asText().trim());
            }
            for (SopEntity candidate : candidates) {
                if (candidate.getId() != null && candidate.getId() == id) {
                    return candidate;
                }
            }
        } catch (Exception e) {
            log.warn("[SOP] LLM router failed (fail-open): {}", e.getMessage());
        }
        return null;
    }

    private ModelConfigEntity resolveModel() {
        try {
            String modelId = properties.getRouter().getModelId();
            if (modelId != null && !modelId.isBlank()) {
                return modelConfigService.getModel(Long.parseLong(modelId.trim()));
            }
        } catch (Exception e) {
            log.warn("[SOP] Invalid router modelId, falling back to default: {}", e.getMessage());
        }
        return modelConfigService.getDefaultModel();
    }

    private String renderCandidates(List<SopEntity> candidates) {
        StringBuilder sb = new StringBuilder();
        for (SopEntity sop : candidates) {
            sb.append("- id=").append(sop.getId())
                    .append(" | name=").append(sop.getName())
                    .append(" | description=").append(nullToEmpty(sop.getDescription()))
                    .append(" | triggers=").append(String.join(", ", sopService.parseTriggers(sop)))
                    .append('\n');
        }
        return sb.toString();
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

    private String nullToEmpty(String value) {
        return value == null ? "" : value;
    }

    private record Scored(SopEntity sop, double score) {
    }
}