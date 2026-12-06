package com.aiworker.cost;

import java.time.Instant;

/**
 * Cost report query. {@code from} is inclusive, {@code to} exclusive.
 * {@code workflowId} narrows run-cost dimensions; ignored by telemetry
 * dimensions (node / provider-model) which aggregate LLM rows directly.
 */
public record CostReportQuery(String dimension, Instant from, Instant to, Long workflowId) {
}
