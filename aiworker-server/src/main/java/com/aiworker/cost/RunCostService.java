package com.aiworker.cost;

import com.aiworker.cost.model.CostAmount;
import com.aiworker.cost.model.CostStatus;
import com.aiworker.cost.model.PriceVersionEntity;
import com.aiworker.cost.model.RunCostEntity;
import com.aiworker.cost.model.UsageTokens;
import com.aiworker.cost.repository.RunCostMapper;
import com.aiworker.workflow.model.WorkflowRunEntity;
import com.aiworker.workflow.repository.WorkflowRunMapper;
import com.aiworker.workflow.telemetry.TelemetryCategory;
import com.aiworker.workflow.telemetry.model.RunTelemetryEntity;
import com.aiworker.workflow.telemetry.repository.RunTelemetryMapper;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.toolkit.IdWorker;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * Computes and persists the per-run cost roll-up from LLM telemetry. Each
 * LLM row is priced against the version window covering its {@code create_time};
 * the resolved amount is written back onto the telemetry row so reports can
 * aggregate without re-resolving prices.
 *
 * <p>Status roll-up: any unpriced LLM row makes the run {@code unknown} with a
 * null total (unknown is never zero); otherwise the run is {@code estimated}
 * and amounts are the component sums. Idempotent — recompute updates the
 * existing row by {@code run_id}.
 */
@Service
public class RunCostService {

    private final WorkflowRunMapper runs;
    private final RunTelemetryMapper telemetry;
    private final RunCostMapper costs;
    private final PriceVersionService prices;
    private final CostCalculator calculator;

    public RunCostService(WorkflowRunMapper runs, RunTelemetryMapper telemetry,
                          RunCostMapper costs, PriceVersionService prices,
                          CostCalculator calculator) {
        this.runs = runs;
        this.telemetry = telemetry;
        this.costs = costs;
        this.prices = prices;
        this.calculator = calculator;
    }

    /**
     * Internal entry point used by the run-finish path; no workspace fence.
     * Runs in its own transaction so a roll-up failure cannot mark the
     * caller's run transaction rollback-only.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public RunCostEntity compute(long runId) {
        WorkflowRunEntity run = runs.selectById(runId);
        if (run == null) {
            throw new IllegalArgumentException("run not found: runId=" + runId);
        }
        return computeFor(run);
    }

    /** API entry point; a run outside {@code workspaceId} answers as not found. */
    @Transactional
    public RunCostEntity compute(long workspaceId, long runId) {
        WorkflowRunEntity run = runs.selectById(runId);
        if (run == null || run.getWorkspaceId() == null || run.getWorkspaceId() != workspaceId) {
            throw new IllegalArgumentException("run not found: runId=" + runId
                    + ", workspaceId=" + workspaceId);
        }
        return computeFor(run);
    }

    private RunCostEntity computeFor(WorkflowRunEntity run) {
        List<RunTelemetryEntity> rows = telemetry.selectList(
                new LambdaQueryWrapper<RunTelemetryEntity>()
                        .eq(RunTelemetryEntity::getRunId, run.getId())
                        .eq(RunTelemetryEntity::getCategory, TelemetryCategory.LLM));

        Totals totals = new Totals();
        for (RunTelemetryEntity row : rows) {
            UsageTokens tokens = tokensOf(row);
            totals.addTokens(tokens);
            CostAmount amount = price(row, tokens);
            if (amount.status() == CostStatus.UNKNOWN) {
                row.setCostStatus("unknown");
                row.setCostAmount(null);
                row.setCurrency(null);
                row.setPriceVersionId(null);
                totals.unpriced = true;
                totals.unpricedTokens += tokens.totalTokens();
            } else {
                row.setCostStatus("estimated");
                row.setCostAmount(amount.total());
                row.setCurrency(amount.currency());
                row.setPriceVersionId(amount.priceVersionId());
                totals.addAmount(amount);
            }
            telemetry.updateById(row);
        }

        RunCostEntity existing = costs.selectOne(new LambdaQueryWrapper<RunCostEntity>()
                .eq(RunCostEntity::getRunId, run.getId())
                .last("LIMIT 1"));
        RunCostEntity cost = existing == null ? new RunCostEntity() : existing;
        if (existing == null) {
            cost.setId(IdWorker.getId());
        }
        cost.setWorkspaceId(run.getWorkspaceId());
        cost.setWorkflowId(run.getWorkflowId());
        cost.setRunId(run.getId());
        cost.setPromptTokens(totals.prompt);
        cost.setCompletionTokens(totals.completion);
        cost.setCacheReadTokens(totals.cacheRead);
        cost.setCacheWriteTokens(totals.cacheWrite);
        cost.setReasoningTokens(totals.reasoning);
        cost.setUnpricedTokens(totals.unpricedTokens);
        cost.setComputedAt(Instant.now());
        if (totals.unpriced) {
            cost.setCostStatus("unknown");
            cost.setCurrency(null);
            cost.setInputAmount(null);
            cost.setOutputAmount(null);
            cost.setCacheReadAmount(null);
            cost.setCacheWriteAmount(null);
            cost.setReasoningAmount(null);
            cost.setTotalAmount(null);
        } else {
            cost.setCostStatus("estimated");
            cost.setCurrency(totals.currency);
            cost.setInputAmount(totals.input);
            cost.setOutputAmount(totals.output);
            cost.setCacheReadAmount(totals.cacheReadAmount);
            cost.setCacheWriteAmount(totals.cacheWriteAmount);
            cost.setReasoningAmount(totals.reasoningAmount);
            cost.setTotalAmount(totals.total);
        }
        if (existing == null) {
            costs.insert(cost);
        } else {
            costs.updateById(cost);
        }
        return cost;
    }

    private CostAmount price(RunTelemetryEntity row, UsageTokens tokens) {
        String provider = trimToNull(row.getProvider());
        String model = trimToNull(row.getModel());
        if (provider == null || model == null || row.getCreateTime() == null) {
            return CostAmount.unknown();
        }
        Optional<PriceVersionEntity> version = prices.resolve(provider, model, row.getCreateTime());
        return calculator.calculate(tokens, version.orElse(null));
    }

    private static UsageTokens tokensOf(RunTelemetryEntity row) {
        return new UsageTokens(nz(row.getPromptTokens()), nz(row.getCompletionTokens()),
                nz(row.getCacheReadTokens()), nz(row.getCacheWriteTokens()),
                nz(row.getReasoningTokens()));
    }

    private static long nz(Long value) {
        return value == null ? 0L : value;
    }

    private static String trimToNull(String value) {
        if (value == null) return null;
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static final class Totals {
        long prompt;
        long completion;
        long cacheRead;
        long cacheWrite;
        long reasoning;
        long unpricedTokens;
        boolean unpriced;
        String currency;
        BigDecimal input = BigDecimal.ZERO;
        BigDecimal output = BigDecimal.ZERO;
        BigDecimal cacheReadAmount = BigDecimal.ZERO;
        BigDecimal cacheWriteAmount = BigDecimal.ZERO;
        BigDecimal reasoningAmount = BigDecimal.ZERO;
        BigDecimal total = BigDecimal.ZERO;

        void addTokens(UsageTokens tokens) {
            prompt += tokens.prompt();
            completion += tokens.completion();
            cacheRead += tokens.cacheRead();
            cacheWrite += tokens.cacheWrite();
            reasoning += tokens.reasoning();
        }

        void addAmount(CostAmount amount) {
            if (currency == null) currency = amount.currency();
            input = input.add(amount.input());
            output = output.add(amount.output());
            cacheReadAmount = cacheReadAmount.add(amount.cacheRead());
            cacheWriteAmount = cacheWriteAmount.add(amount.cacheWrite());
            reasoningAmount = reasoningAmount.add(amount.reasoning());
            total = total.add(amount.total());
        }
    }
}
