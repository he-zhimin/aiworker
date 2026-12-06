package com.aiworker.sop;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * SOP runtime settings.
 */
@Data
@ConfigurationProperties(prefix = "aiworker.sop")
public class SopProperties {

    private Router router = new Router();

    private Generation generation = new Generation();

    @Data
    public static class Generation {
        /** Optional model override; blank uses the default model. */
        private String modelId;

        /** Hard timeout for the generation LLM call; on timeout a basic draft is returned. */
        private int timeoutSeconds = 20;

        /** Max characters of source material sent to the model. */
        private int maxContentChars = 12000;
    }

    @Data
    public static class Router {
        /** Master switch for automatic SOP activation. */
        private boolean enabled = true;

        /**
         * When lexical matching is inconclusive, ask the default model to
         * choose among the candidate SOPs. Disable for zero-cost deployments.
         */
        private boolean llmEnabled = true;

        /** Minimum lexical score required to skip the LLM tie-break. */
        private double lexicalThreshold = 6.0;

        /** Max published SOPs considered per turn. */
        private int maxCandidates = 20;

        /** Optional model override; blank uses the default model. */
        private String modelId;
    }
}