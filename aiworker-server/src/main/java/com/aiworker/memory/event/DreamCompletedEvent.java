package com.aiworker.memory.event;

import com.aiworker.memory.service.DreamReport;

/**
 * Published when a dream consolidation completes successfully.
 *
 * @param report the structured dream report
 * @author aiworker Team
 */
public record DreamCompletedEvent(DreamReport report) {}
