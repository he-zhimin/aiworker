package com.aiworker.memory.fact.extraction;

import java.util.List;

/**
 * Strategy interface for extracting facts from markdown content.
 *
 * @author aiworker Team
 */
public interface EntityExtractor {

    List<ExtractedFact> extract(Long agentId, String filename, String content);
}
