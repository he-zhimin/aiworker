package com.aiworker.cost;

import com.aiworker.cost.model.RunCostEntity;
import com.aiworker.cost.repository.RunCostMapper;
import com.aiworker.workflow.telemetry.TelemetryCategory;
import com.aiworker.workflow.telemetry.model.RunTelemetryEntity;
import com.aiworker.workflow.telemetry.repository.RunTelemetryMapper;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * Aggregates run costs along the requested dimension. Run-cost dimensions
 * (day / workflow / run) read the rolled-up {@code aiworker_workflow_run_cost}
 * rows; node and provider-model dimensions aggregate LLM telemetry directly,
 * using the cost columns written by {@link RunCostService}.
 *
 * <p>Unknown (unpriced) work never contributes to amounts; it is surfaced via
 * {@code unknownRuns} and {@code unpricedTokens} at both bucket and report
 * level. The workspace filter is always pushed into the SQL wrapper.
 */
@Service
public class CostReportService {

    private final RunCostMapper costs;
    private final RunTelemetryMapper telemetry;

    public CostReportService(RunCostMapper costs, RunTelemetryMapper telemetry) {
        this.costs = costs;
        this.telemetry = telemetry;
    }

    public CostReport report(long workspaceId, CostReportQuery query) {
        CostDimension dimension = CostDimension.parse(query == null ? null : query.dimension());
        Instant from = query == null ? null : query.from();
        Instant to = query == null ? null : query.to();
        Long workflowId = query == null ? null : query.workflowId();

        Map<String, Bucket> buckets = new TreeMap<>();
        if (dimension.fromRunCosts()) {
            QueryWrapper<RunCostEntity> wrapper = new QueryWrapper<RunCostEntity>()
                    .eq("workspace_id", workspaceId);
            if (workflowId != null) {
                wrapper.eq("workflow_id", workflowId);
            }
            if (from != null) {
                wrapper.ge("computed_at", from);
            }
            if (to != null) {
                wrapper.lt("computed_at", to);
            }
            for (RunCostEntity row : costs.selectList(wrapper)) {
                bucket(buckets, keyOf(dimension, row)).addCostRow(row);
            }
        } else {
            QueryWrapper<RunTelemetryEntity> wrapper = new QueryWrapper<RunTelemetryEntity>()
                    .eq("workspace_id", workspaceId)
                    .eq("category", TelemetryCategory.LLM);
            if (from != null) {
                wrapper.ge("create_time", from);
            }
            if (to != null) {
                wrapper.lt("create_time", to);
            }
            for (RunTelemetryEntity row : telemetry.selectList(wrapper)) {
                bucket(buckets, keyOf(dimension, row)).addTelemetryRow(row);
            }
        }

        Set<Long> allRuns = new HashSet<>();
        Set<Long> unknownRuns = new HashSet<>();
        long unpricedTokens = 0L;
        BigDecimal total = BigDecimal.ZERO;
        String currency = null;
        List<CostReportRow> rows = new ArrayList<>(buckets.size());
        for (Map.Entry<String, Bucket> entry : buckets.entrySet()) {
            Bucket b = entry.getValue();
            allRuns.addAll(b.runIds);
            unknownRuns.addAll(b.unknownRunIds);
            unpricedTokens += b.unpricedTokens;
            total = total.add(b.total);
            if (currency == null) {
                currency = b.currency;
            }
            rows.add(new CostReportRow(entry.getKey(), b.currency, b.runIds.size(),
                    b.unknownRunIds.size(), b.prompt, b.completion, b.cacheRead, b.cacheWrite,
                    b.reasoning, b.total, b.unpricedTokens));
        }
        rows.sort((a, b) -> a.key().compareTo(b.key()));

        return new CostReport(dimension.name(), from, to, currency, total,
                allRuns.size(), unknownRuns.size(), unpricedTokens, rows);
    }

    private static Bucket bucket(Map<String, Bucket> buckets, String key) {
        return buckets.computeIfAbsent(key, k -> new Bucket());
    }

    private static String keyOf(CostDimension dimension, RunCostEntity row) {
        return switch (dimension) {
            case DAY -> day(row.getComputedAt());
            case WORKFLOW -> String.valueOf(row.getWorkflowId());
            case RUN -> String.valueOf(row.getRunId());
            default -> throw new IllegalStateException("not a run-cost dimension: " + dimension);
        };
    }

    private static String keyOf(CostDimension dimension, RunTelemetryEntity row) {
        return switch (dimension) {
            case NODE -> row.getNodeName() == null ? "" : row.getNodeName();
            case PROVIDER_MODEL -> (row.getProvider() == null ? "" : row.getProvider())
                    + "/" + (row.getModel() == null ? "" : row.getModel());
            default -> throw new IllegalStateException("not a telemetry dimension: " + dimension);
        };
    }

    private static String day(Instant at) {
        return at == null ? "unknown" : at.atZone(ZoneOffset.UTC).toLocalDate().toString();
    }

    private static long nz(Long value) {
        return value == null ? 0L : value;
    }

    private static final class Bucket {
        final Set<Long> runIds = new HashSet<>();
        final Set<Long> unknownRunIds = new HashSet<>();
        long prompt;
        long completion;
        long cacheRead;
        long cacheWrite;
        long reasoning;
        long unpricedTokens;
        String currency;
        BigDecimal total = BigDecimal.ZERO;

        void addCostRow(RunCostEntity row) {
            runIds.add(row.getRunId());
            prompt += nz(row.getPromptTokens());
            completion += nz(row.getCompletionTokens());
            cacheRead += nz(row.getCacheReadTokens());
            cacheWrite += nz(row.getCacheWriteTokens());
            reasoning += nz(row.getReasoningTokens());
            unpricedTokens += nz(row.getUnpricedTokens());
            if ("unknown".equalsIgnoreCase(row.getCostStatus())) {
                unknownRunIds.add(row.getRunId());
            } else if (row.getTotalAmount() != null) {
                total = total.add(row.getTotalAmount());
                if (currency == null) {
                    currency = row.getCurrency();
                }
            }
        }

        void addTelemetryRow(RunTelemetryEntity row) {
            runIds.add(row.getRunId());
            prompt += nz(row.getPromptTokens());
            completion += nz(row.getCompletionTokens());
            cacheRead += nz(row.getCacheReadTokens());
            cacheWrite += nz(row.getCacheWriteTokens());
            reasoning += nz(row.getReasoningTokens());
            boolean unknown = !"estimated".equalsIgnoreCase(row.getCostStatus())
                    || row.getCostAmount() == null;
            if (unknown) {
                unknownRunIds.add(row.getRunId());
                unpricedTokens += nz(row.getPromptTokens()) + nz(row.getCompletionTokens())
                        + nz(row.getCacheReadTokens()) + nz(row.getCacheWriteTokens())
                        + nz(row.getReasoningTokens());
            } else {
                total = total.add(row.getCostAmount());
                if (currency == null) {
                    currency = row.getCurrency();
                }
            }
        }
    }
}
