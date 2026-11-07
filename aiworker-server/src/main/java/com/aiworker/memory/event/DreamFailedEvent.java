package com.aiworker.memory.event;

import com.aiworker.memory.service.DreamReport;

/**
 * Published when a dream consolidation fails.
 *
 * @param report the structured dream report (status=FAILED)
 * @author aiworker Team
 */
public record DreamFailedEvent(DreamReport report) {}
