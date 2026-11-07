package com.aiworker.wiki.job.strategy;

import com.aiworker.wiki.job.WikiJobStep;
import com.aiworker.wiki.job.model.WikiProcessingJobEntity;
import com.aiworker.wiki.model.WikiKnowledgeBaseEntity;

/**
 * RFC-030: Strategy for selecting a model for a specific processing step.
 * Implementations are evaluated in @Order priority; first non-null result wins.
 */
public interface WikiStepModelStrategy {

    boolean supports(WikiJobStep step);

    /**
     * Select a model ID for the given job and step.
     *
     * @return model ID, or null to defer to the next strategy
     */
    Long selectModelId(WikiProcessingJobEntity job, WikiKnowledgeBaseEntity kb, WikiJobStep step);
}
