package com.aiworker.wiki.discovery.dto;

/**
 * Evidence pointer for a discovery suggestion: which raw material and which
 * excerpt supported it.
 */
public record DiscoverySourceRef(Long rawId, String excerpt) {
}