package com.aiworker.wiki.job.strategy;

import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import com.aiworker.wiki.job.WikiJobStep;
import com.aiworker.wiki.job.WikiKbConfig;
import com.aiworker.wiki.job.WikiKbConfigParser;
import com.aiworker.wiki.job.model.WikiProcessingJobEntity;
import com.aiworker.wiki.model.WikiKnowledgeBaseEntity;

import java.util.Map;

/**
 * RFC-030: Highest-priority strategy — uses per-KB step model overrides
 * from the KB's configContent JSON.
 */
@Slf4j
@Component
@Order(1)
@RequiredArgsConstructor
public class KbConfigStepModelStrategy implements WikiStepModelStrategy {

    private final ObjectMapper objectMapper;

    @Override
    public boolean supports(WikiJobStep step) { return true; }

    @Override
    public Long selectModelId(WikiProcessingJobEntity job, WikiKnowledgeBaseEntity kb, WikiJobStep step) {
        if (kb == null || kb.getConfigContent() == null) return null;
        WikiKbConfig config = WikiKbConfigParser.parse(objectMapper, kb.getConfigContent());
        if (config == null) return null;
        Map<String, Long> stepModels = config.getStepModels();
        if (stepModels == null) return null;
        String key = job.getJobType() + "." + step.name().toLowerCase();
        return stepModels.get(key);
    }
}
