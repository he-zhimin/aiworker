package com.aiworker.cost;

import com.aiworker.cost.model.CostStatus;
import com.aiworker.cost.model.PriceVersionEntity;
import com.aiworker.cost.model.RunCostEntity;
import com.aiworker.cost.repository.RunCostMapper;
import com.aiworker.workflow.model.WorkflowRunEntity;
import com.aiworker.workflow.repository.WorkflowRunMapper;
import com.aiworker.workflow.telemetry.TelemetryCategory;
import com.aiworker.workflow.telemetry.model.RunTelemetryEntity;
import com.aiworker.workflow.telemetry.repository.RunTelemetryMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class RunCostServiceTest {

    @Mock WorkflowRunMapper runs;
    @Mock RunTelemetryMapper telemetry;
    @Mock RunCostMapper costs;
    @Mock PriceVersionService prices;

    private RunCostService service() {
        return new RunCostService(runs, telemetry, costs, prices, new CostCalculator());
    }

    @Test
    void pricedUsageSumsAcrossModels() {
        when(runs.selectById(42L)).thenReturn(run(42L, 7L, 3L));
        RunTelemetryEntity a = llmRow(101L, 42L, 7L, "dashscope", "qwen-max",
                1_000_000, 500_000, 200_000, 100_000, 50_000);
        RunTelemetryEntity b = llmRow(102L, 42L, 7L, "dashscope", "qwen-plus", 100, 50, 0, 0, 0);
        when(telemetry.selectList(any())).thenReturn(List.of(a, b));
        when(prices.resolve("dashscope", "qwen-max", a.getCreateTime()))
                .thenReturn(Optional.of(price(11L, "2.4", "9.6", "0.6", "3.0", "1.2")));
        when(prices.resolve("dashscope", "qwen-plus", b.getCreateTime()))
                .thenReturn(Optional.of(price(12L, "1.0", "2.0", "0", "0", "0")));
        when(costs.selectOne(any())).thenReturn(null);

        RunCostEntity cost = service().compute(42L);

        assertEquals(CostStatus.ESTIMATED.name().toLowerCase(), cost.getCostStatus());
        assertEquals(new BigDecimal("7.680200"), cost.getTotalAmount());
        assertEquals("CNY", cost.getCurrency());
        assertEquals(1_000_100L, cost.getPromptTokens());
        assertEquals(500_050L, cost.getCompletionTokens());
        assertEquals(0L, cost.getUnpricedTokens());
        assertEquals(7L, cost.getWorkspaceId());
        assertEquals(3L, cost.getWorkflowId());
        assertEquals("estimated", a.getCostStatus());
        assertEquals(11L, a.getPriceVersionId());
        assertEquals(new BigDecimal("7.680000"), a.getCostAmount());
        ArgumentCaptor<RunCostEntity> captor = ArgumentCaptor.forClass(RunCostEntity.class);
        verify(costs).insert(captor.capture());
        assertNotNull(captor.getValue().getId());
    }

    @Test
    void unpricedRowMakesRunUnknownAndCountsTokens() {
        when(runs.selectById(42L)).thenReturn(run(42L, 7L, 3L));
        RunTelemetryEntity a = llmRow(101L, 42L, 7L, "dashscope", "qwen-max", 10, 5, 0, 0, 0);
        RunTelemetryEntity b = llmRow(102L, 42L, 7L, "dashscope", "qwen-plus", 100, 50, 0, 0, 0);
        when(telemetry.selectList(any())).thenReturn(List.of(a, b));
        when(prices.resolve("dashscope", "qwen-max", a.getCreateTime()))
                .thenReturn(Optional.of(price(11L, "2.4", "9.6", "0.6", "3.0", "1.2")));
        when(prices.resolve("dashscope", "qwen-plus", b.getCreateTime()))
                .thenReturn(Optional.empty());
        when(costs.selectOne(any())).thenReturn(null);

        RunCostEntity cost = service().compute(42L);

        assertEquals("unknown", cost.getCostStatus());
        assertNull(cost.getTotalAmount(), "unknown run cost must stay null, not zero");
        assertNull(cost.getInputAmount());
        assertNull(cost.getCurrency());
        assertEquals(150L, cost.getUnpricedTokens());
        assertEquals("unknown", b.getCostStatus());
        assertNull(b.getCostAmount());
        verify(costs).insert(any(RunCostEntity.class));
    }

    @Test
    void recomputeUpdatesExistingRowInsteadOfDuplicating() {
        when(runs.selectById(42L)).thenReturn(run(42L, 7L, 3L));
        RunTelemetryEntity a = llmRow(101L, 42L, 7L, "dashscope", "qwen-max", 100, 50, 0, 0, 0);
        when(telemetry.selectList(any())).thenReturn(List.of(a));
        when(prices.resolve("dashscope", "qwen-max", a.getCreateTime()))
                .thenReturn(Optional.of(price(11L, "1.0", "2.0", "0", "0", "0")));
        RunCostEntity existing = new RunCostEntity();
        existing.setId(9L);
        existing.setRunId(42L);
        when(costs.selectOne(any())).thenReturn(existing);

        RunCostEntity cost = service().compute(42L);

        assertEquals(9L, cost.getId());
        assertEquals(new BigDecimal("0.000200"), cost.getTotalAmount());
        verify(costs).updateById(existing);
        verify(costs, never()).insert(any(RunCostEntity.class));
    }

    @Test
    void rowsWithoutProviderOrModelStayUnpricedWithoutLookup() {
        when(runs.selectById(42L)).thenReturn(run(42L, 7L, 3L));
        RunTelemetryEntity bare = llmRow(101L, 42L, 7L, null, null, 10, 5, 0, 0, 0);
        when(telemetry.selectList(any())).thenReturn(List.of(bare));
        when(costs.selectOne(any())).thenReturn(null);

        RunCostEntity cost = service().compute(42L);

        assertEquals("unknown", cost.getCostStatus());
        assertEquals(15L, cost.getUnpricedTokens());
        verify(prices, never()).resolve(any(), any(), any());
    }

    @Test
    void crossWorkspaceRunIsReportedAsNotFound() {
        when(runs.selectById(42L)).thenReturn(run(42L, 7L, 3L));

        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> service().compute(99L, 42L));

        assertTrue(ex.getMessage().contains("runId=42"), ex.getMessage());
        assertTrue(ex.getMessage().contains("workspaceId=99"), ex.getMessage());
        verify(telemetry, never()).selectList(any());
    }

    private static WorkflowRunEntity run(long id, long workspaceId, long workflowId) {
        WorkflowRunEntity run = new WorkflowRunEntity();
        run.setId(id);
        run.setWorkspaceId(workspaceId);
        run.setWorkflowId(workflowId);
        return run;
    }

    private static RunTelemetryEntity llmRow(long id, long runId, long workspaceId,
                                             String provider, String model,
                                             long prompt, long completion,
                                             long cacheRead, long cacheWrite, long reasoning) {
        RunTelemetryEntity row = new RunTelemetryEntity();
        row.setId(id);
        row.setRunId(runId);
        row.setWorkspaceId(workspaceId);
        row.setCategory(TelemetryCategory.LLM);
        row.setNodeName("build");
        row.setProvider(provider);
        row.setModel(model);
        row.setPromptTokens(prompt);
        row.setCompletionTokens(completion);
        row.setCacheReadTokens(cacheRead);
        row.setCacheWriteTokens(cacheWrite);
        row.setReasoningTokens(reasoning);
        row.setCreateTime(Instant.parse("2026-03-15T00:00:00Z"));
        return row;
    }

    private static PriceVersionEntity price(long id, String input, String output,
                                            String cacheRead, String cacheWrite, String reasoning) {
        PriceVersionEntity price = new PriceVersionEntity();
        price.setId(id);
        price.setProvider("dashscope");
        price.setModel("qwen-max");
        price.setCurrency("CNY");
        price.setInputPricePerM(new BigDecimal(input));
        price.setOutputPricePerM(new BigDecimal(output));
        price.setCacheReadPricePerM(new BigDecimal(cacheRead));
        price.setCacheWritePricePerM(new BigDecimal(cacheWrite));
        price.setReasoningPricePerM(new BigDecimal(reasoning));
        return price;
    }
}
