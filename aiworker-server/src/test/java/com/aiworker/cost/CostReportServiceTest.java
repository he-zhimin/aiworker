package com.aiworker.cost;

import com.aiworker.cost.model.RunCostEntity;
import com.aiworker.cost.repository.RunCostMapper;
import com.aiworker.workflow.telemetry.TelemetryCategory;
import com.aiworker.workflow.telemetry.model.RunTelemetryEntity;
import com.aiworker.workflow.telemetry.repository.RunTelemetryMapper;
import com.baomidou.mybatisplus.core.conditions.Wrapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class CostReportServiceTest {

    @Mock RunCostMapper costs;
    @Mock RunTelemetryMapper telemetry;

    private CostReportService service() {
        return new CostReportService(costs, telemetry);
    }

    @Test
    void dayGroupingExcludesUnknownAmountsButCountsThem() {
        when(costs.selectList(any())).thenReturn(List.of(
                runCost(1L, 7L, 3L, "estimated", "1.500000", 10, 0,
                        Instant.parse("2026-03-15T10:00:00Z")),
                runCost(2L, 7L, 3L, "estimated", "2.500000", 20, 0,
                        Instant.parse("2026-03-15T11:00:00Z")),
                runCost(3L, 7L, 3L, "unknown", null, 30, 30,
                        Instant.parse("2026-03-16T09:00:00Z"))));

        CostReport report = service().report(7L,
                new CostReportQuery("DAY", null, null, null));

        assertEquals("DAY", report.dimension());
        assertEquals(3L, report.runs());
        assertEquals(1L, report.unknownRuns());
        assertEquals(30L, report.unpricedTokens());
        assertEquals(0, new BigDecimal("4.000000").compareTo(report.totalAmount()));
        assertEquals(2, report.rows().size());
        CostReportRow first = report.rows().get(0);
        assertEquals("2026-03-15", first.key());
        assertEquals(2L, first.runs());
        assertEquals(0L, first.unknownRuns());
        assertEquals(0, new BigDecimal("4.000000").compareTo(first.totalAmount()));
        CostReportRow second = report.rows().get(1);
        assertEquals("2026-03-16", second.key());
        assertEquals(1L, second.unknownRuns());
        assertEquals(0, BigDecimal.ZERO.compareTo(second.totalAmount()));
        assertEquals(30L, second.promptTokens());
    }

    @Test
    void workflowGroupingUsesWorkflowId() {
        when(costs.selectList(any())).thenReturn(List.of(
                runCost(1L, 7L, 3L, "estimated", "1.000000", 10, 0,
                        Instant.parse("2026-03-15T10:00:00Z")),
                runCost(2L, 7L, 5L, "estimated", "2.000000", 10, 0,
                        Instant.parse("2026-03-15T10:00:00Z"))));

        CostReport report = service().report(7L,
                new CostReportQuery("WORKFLOW", null, null, null));

        assertEquals(2, report.rows().size());
        assertEquals("3", report.rows().get(0).key());
        assertEquals("5", report.rows().get(1).key());
        assertEquals(0, new BigDecimal("2.000000").compareTo(report.rows().get(1).totalAmount()));
    }

    @Test
    void providerModelGroupingUsesTelemetryCostColumns() {
        when(telemetry.selectList(any())).thenReturn(List.of(
                llm(1L, 42L, 7L, "build", "dashscope", "qwen-max", "estimated", "2.000000",
                        100, 50),
                llm(2L, 43L, 7L, "build", "dashscope", "qwen-max", "estimated", "1.000000",
                        10, 5),
                llm(3L, 44L, 7L, "review", "dashscope", "qwen-plus", "unknown", null,
                        100, 100)));

        CostReport report = service().report(7L,
                new CostReportQuery("PROVIDER_MODEL", null, null, null));

        assertEquals("PROVIDER_MODEL", report.dimension());
        assertEquals(3L, report.runs());
        assertEquals(1L, report.unknownRuns());
        assertEquals(200L, report.unpricedTokens());
        assertEquals(2, report.rows().size());
        CostReportRow max = report.rows().get(0);
        assertEquals("dashscope/qwen-max", max.key());
        assertEquals(2L, max.runs());
        assertEquals(0L, max.unknownRuns());
        assertEquals(0, new BigDecimal("3.000000").compareTo(max.totalAmount()));
        CostReportRow plus = report.rows().get(1);
        assertEquals("dashscope/qwen-plus", plus.key());
        assertEquals(1L, plus.unknownRuns());
        assertEquals(200L, plus.unpricedTokens());
    }

    @Test
    void nodeGroupingUsesNodeName() {
        when(telemetry.selectList(any())).thenReturn(List.of(
                llm(1L, 42L, 7L, "build", "dashscope", "qwen-max", "estimated", "1.000000", 10, 5),
                llm(2L, 42L, 7L, "review", "dashscope", "qwen-max", "estimated", "2.000000", 10, 5)));

        CostReport report = service().report(7L,
                new CostReportQuery("NODE", null, null, null));

        assertEquals(2, report.rows().size());
        assertEquals("build", report.rows().get(0).key());
        assertEquals("review", report.rows().get(1).key());
        assertEquals(1L, report.runs());
    }

    @Test
    void invalidDimensionMessageCarriesValue() {
        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> service().report(7L, new CostReportQuery("YEAR", null, null, null)));

        assertTrue(ex.getMessage().contains("YEAR"), ex.getMessage());
    }

    @SuppressWarnings("unchecked")
    @Test
    void workspaceAndWindowFiltersArePushedIntoQueries() {
        when(costs.selectList(any())).thenReturn(List.of());
        Instant from = Instant.parse("2026-03-01T00:00:00Z");
        Instant to = Instant.parse("2026-04-01T00:00:00Z");

        service().report(7L, new CostReportQuery("RUN", from, to, null));

        ArgumentCaptor<Wrapper<RunCostEntity>> captor = ArgumentCaptor.forClass(Wrapper.class);
        verify(costs).selectList(captor.capture());
        String sql = captor.getValue().getSqlSegment();
        assertNotNull(sql);
        assertTrue(sql.contains("workspace_id"), sql);
        assertTrue(sql.contains("computed_at"), sql);

        when(telemetry.selectList(any())).thenReturn(List.of());
        service().report(7L, new CostReportQuery("NODE", from, to, null));
        ArgumentCaptor<Wrapper<RunTelemetryEntity>> telemetryCaptor = ArgumentCaptor.forClass(Wrapper.class);
        verify(telemetry).selectList(telemetryCaptor.capture());
        String telemetrySql = telemetryCaptor.getValue().getSqlSegment();
        assertTrue(telemetrySql.contains("workspace_id"), telemetrySql);
        assertTrue(telemetrySql.contains("category"), telemetrySql);
        assertTrue(telemetrySql.contains("create_time"), telemetrySql);
    }

    private static RunCostEntity runCost(long id, long workspaceId, long workflowId, String status,
                                         String total, long prompt, long unpriced, Instant computedAt) {
        RunCostEntity row = new RunCostEntity();
        row.setId(id);
        row.setRunId(id);
        row.setWorkspaceId(workspaceId);
        row.setWorkflowId(workflowId);
        row.setCostStatus(status);
        row.setCurrency("CNY");
        row.setTotalAmount(total == null ? null : new BigDecimal(total));
        row.setInputAmount(total == null ? null : new BigDecimal(total));
        row.setPromptTokens(prompt);
        row.setCompletionTokens(0L);
        row.setCacheReadTokens(0L);
        row.setCacheWriteTokens(0L);
        row.setReasoningTokens(0L);
        row.setUnpricedTokens(unpriced);
        row.setComputedAt(computedAt);
        return row;
    }

    private static RunTelemetryEntity llm(long id, long runId, long workspaceId, String node,
                                          String provider, String model, String status,
                                          String cost, long prompt, long completion) {
        RunTelemetryEntity row = new RunTelemetryEntity();
        row.setId(id);
        row.setRunId(runId);
        row.setWorkspaceId(workspaceId);
        row.setCategory(TelemetryCategory.LLM);
        row.setNodeName(node);
        row.setProvider(provider);
        row.setModel(model);
        row.setCostStatus(status);
        row.setCostAmount(cost == null ? null : new BigDecimal(cost));
        row.setCurrency("CNY");
        row.setPromptTokens(prompt);
        row.setCompletionTokens(completion);
        row.setCacheReadTokens(0L);
        row.setCacheWriteTokens(0L);
        row.setReasoningTokens(0L);
        row.setCreateTime(Instant.parse("2026-03-15T00:00:00Z"));
        return row;
    }
}
