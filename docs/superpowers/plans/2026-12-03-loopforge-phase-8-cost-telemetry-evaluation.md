# Phase 8: Cost, Telemetry and Run Evaluation Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Make workflow runs cost-traceable (price versions → estimated/unknown amounts), emit unified telemetry, evaluate runs on six dimensions, and let an operator apply/roll back audited suggestions that produce new workflow revisions.

**Architecture:** Price versions are global, money is computed from LLM telemetry pinned to the price version effective at record time. Telemetry rows are the single source for cost reports and evaluation. Evaluation is deterministic (no LLM judge) and writes findings + suggestions; graph-changing suggestions create an append-only revision, agent-gate suggestions mutate gate rows, both audited and reversible.

**Tech Stack:** Java 21, Spring Boot 3.5.16, MyBatis-Plus, Flyway (V216–V219 × H2/MySQL/Kingbase), JUnit 5 + Mockito, `@SpringBootTest(RANDOM_PORT)` acceptance.

**Spec:** `docs/superpowers/specs/2026-12-02-loopforge-full-alignment-design.md` §5.6, §6 Phase 8, §9.

## Global Constraints

- New migrations only V216+; never edit applied migrations; every migration ships H2 (`TIMESTAMP WITH TIME ZONE`, `BOOLEAN`, `INTEGER`), MySQL (`DATETIME(6)`, `TINYINT(1)`, `INT`), Kingbase (`TIMESTAMP WITH TIME ZONE`, `BOOLEAN`, `INTEGER`) variants.
- Cross-workspace IDs answer as not found; error messages carry the real id and actual value.
- New capability defaults preserve old behavior: telemetry/cost computation is write-only side data, evaluation/apply endpoints are `admin`-only, no behavior change for runs without price rows beyond an explicit `unknown` cost.
- Unknown price is never zero: `status=unknown` ⇒ `total_amount NULL`; unpriced token counts are exposed.
- No LLM judging in evaluation; rules are deterministic and thresholds live in `@Value` with production defaults.
- Tokens/prices never logged; tool telemetry stores an args hash, never raw args; error text masked/truncated.
- No hardcoded agent/role rosters; suggestions target data found in the run.
- Read-only DB investigation; do not execute DDL outside Flyway.
- Full verification must show real Maven exit codes; never commit/push.

---

### Task 8.1: Price Versions and Cost Calculator

**Files:**
- Create: `aiworker-server/src/main/resources/db/migration/{h2,mysql,kingbase}/V216__model_price_version.sql`
- Create: `aiworker-server/src/main/java/com/aiworker/cost/model/PriceVersionEntity.java`
- Create: `aiworker-server/src/main/java/com/aiworker/cost/model/CostStatus.java`
- Create: `aiworker-server/src/main/java/com/aiworker/cost/model/UsageTokens.java`
- Create: `aiworker-server/src/main/java/com/aiworker/cost/model/CostAmount.java`
- Create: `aiworker-server/src/main/java/com/aiworker/cost/repository/PriceVersionMapper.java`
- Create: `aiworker-server/src/main/java/com/aiworker/cost/PriceVersionService.java`
- Create: `aiworker-server/src/main/java/com/aiworker/cost/CostCalculator.java`
- Create: `aiworker-server/src/main/java/com/aiworker/cost/api/PriceVersionController.java`
- Test: `aiworker-server/src/test/java/com/aiworker/cost/CostCalculatorTest.java`
- Test: `aiworker-server/src/test/java/com/aiworker/cost/PriceVersionServiceTest.java`

**Interfaces (Produces):**
- `record UsageTokens(long prompt, long completion, long cacheRead, long cacheWrite, long reasoning)`
- `enum CostStatus { REPORTED, ESTIMATED, UNKNOWN }`
- `record CostAmount(CostStatus status, String currency, java.math.BigDecimal input, java.math.BigDecimal output, java.math.BigDecimal cacheRead, java.math.BigDecimal cacheWrite, java.math.BigDecimal reasoning, java.math.BigDecimal total, Long priceVersionId)`
- `CostAmount CostCalculator.calculate(UsageTokens tokens, PriceVersionEntity price)` and `CostAmount CostCalculator.reported(BigDecimal amount, String currency)`
- `Optional<PriceVersionEntity> PriceVersionService.resolve(String provider, String model, Instant at)`
- REST: `GET/POST/PUT/DELETE /api/v1/cost/prices` (admin; `@RequireWorkspaceRole("admin")`).

**DDL (H2; MySQL/Kingbase mirror V213 style):**

```sql
CREATE TABLE aiworker_model_price_version (
    id BIGINT NOT NULL PRIMARY KEY,
    provider VARCHAR(100) NOT NULL,
    model VARCHAR(200) NOT NULL,
    currency VARCHAR(16) NOT NULL,
    input_price_per_m DECIMAL(18,6) NOT NULL,
    output_price_per_m DECIMAL(18,6) NOT NULL,
    cache_read_price_per_m DECIMAL(18,6) NOT NULL,
    cache_write_price_per_m DECIMAL(18,6) NOT NULL,
    reasoning_price_per_m DECIMAL(18,6) NOT NULL,
    effective_from TIMESTAMP WITH TIME ZONE NOT NULL,
    effective_to TIMESTAMP WITH TIME ZONE,
    enabled BOOLEAN NOT NULL,
    note VARCHAR(500),
    created_by BIGINT,
    create_time TIMESTAMP WITH TIME ZONE NOT NULL,
    update_time TIMESTAMP WITH TIME ZONE NOT NULL,
    deleted INTEGER NOT NULL
);
CREATE UNIQUE INDEX uk_price_version ON aiworker_model_price_version (provider, model, effective_from);
CREATE INDEX idx_price_lookup ON aiworker_model_price_version (provider, model, enabled, effective_from);
```

- [x] **Step 1: Write failing calculator tests**

```java
@Test
void pricedUsageProducesEstimatedAmounts() {
    var price = price("dashscope", "qwen-max", "CNY",
            "2.4", "9.6", "0.6", "3.0", "1.2");
    var amount = calculator.calculate(new UsageTokens(1_000_000, 500_000, 200_000, 100_000, 50_000), price);
    assertEquals(CostStatus.ESTIMATED, amount.status());
    assertEquals(new BigDecimal("2.400000"), amount.input());
    assertEquals(new BigDecimal("4.800000"), amount.output());
    assertEquals(new BigDecimal("0.120000"), amount.cacheRead());
    assertEquals(new BigDecimal("0.300000"), amount.cacheWrite());
    assertEquals(new BigDecimal("0.060000"), amount.reasoning());
    assertEquals(new BigDecimal("7.680000"), amount.total());
    assertEquals(price.getId(), amount.priceVersionId());
}

@Test
void missingPriceIsUnknownAndNeverZero() {
    var amount = calculator.calculate(new UsageTokens(100, 100, 0, 0, 0), null);
    assertEquals(CostStatus.UNKNOWN, amount.status());
    assertNull(amount.total(), "unknown cost must stay null, not zero");
    assertNull(amount.currency());
}

@Test
void reportedAmountWins() {
    var amount = calculator.reported(new BigDecimal("1.234567"), "USD");
    assertEquals(CostStatus.REPORTED, amount.status());
    assertEquals(new BigDecimal("1.234567"), amount.total());
}

private PriceVersionEntity price(String provider, String model, String currency,
        String input, String output, String cacheRead, String cacheWrite, String reasoning) {
    var p = new PriceVersionEntity();
    p.setId(11L); p.setProvider(provider); p.setModel(model); p.setCurrency(currency);
    p.setInputPricePerM(new BigDecimal(input)); p.setOutputPricePerM(new BigDecimal(output));
    p.setCacheReadPricePerM(new BigDecimal(cacheRead));
    p.setCacheWritePricePerM(new BigDecimal(cacheWrite));
    p.setReasoningPricePerM(new BigDecimal(reasoning));
    return p;
}
```

- [x] **Step 2: Run test to verify it fails**

Run: `mvn -pl aiworker-server test -Dtest=CostCalculatorTest -Dsurefire.failIfNoSpecifiedTests=false`
Expected: compile failure `cannot find symbol CostCalculator`.

- [x] **Step 3: Implement calculator**

`BigDecimal.divide(BigDecimal.valueOf(1_000_000))` per component, `RoundingMode.HALF_UP` scale 6; total = sum of components; null price → `UNKNOWN` with all amounts/null total; negative usage rejected with `IllegalArgumentException("tokens must be non-negative: prompt=" + prompt)`.

- [x] **Step 4: Write failing price-version resolution tests**

```java
@Test
void resolvePicksLatestWindowCoveringInstant() {
    Instant at = Instant.parse("2026-03-15T00:00:00Z");
    when(mapper.selectList(any())).thenReturn(List.of(
            version(1L, "2026-01-01T00:00:00Z", "2026-03-01T00:00:00Z"),
            version(2L, "2026-03-01T00:00:00Z", null)));
    assertEquals(2L, service.resolve("dashscope", "qwen-max", at).orElseThrow().getId());
}

@Test
void resolveReturnsEmptyWhenOnlyDisabledOrExpiredWindowsExist() {
    when(mapper.selectList(any())).thenReturn(List.of(version(1L, "2026-01-01T00:00:00Z", "2026-02-01T00:00:00Z")));
    assertTrue(service.resolve("dashscope", "qwen-max", Instant.parse("2026-03-01T00:00:00Z")).isEmpty());
}

@Test
void overlappingEffectiveWindowsAreRejectedOnCreate() {
    when(mapper.selectCount(any())).thenReturn(1L);
    var ex = assertThrows(IllegalArgumentException.class, () -> service.create(draft(...)));
    assertTrue(ex.getMessage().contains("overlaps"), ex.getMessage());
    assertTrue(ex.getMessage().contains("provider=dashscope"), ex.getMessage());
    assertTrue(ex.getMessage().contains("model=qwen-max"), ex.getMessage());
}
```

Resolution uses DB-side ordering (`enabled=1`, `deleted=0`, `effective_from<=at`, `effective_to IS NULL OR effective_to>at`, order by effective_from desc).

- [x] **Step 5: Implement entity/mapper/service/controller**, run focused tests, then Step 6: commit is NOT performed (project rule).

---

### Task 8.2: Unified Telemetry Capture

**Files:**
- Create: `aiworker-server/src/main/resources/db/migration/{h2,mysql,kingbase}/V217__workflow_run_telemetry.sql`
- Create: `aiworker-server/src/main/java/com/aiworker/workflow/telemetry/model/RunTelemetryEntity.java`
- Create: `aiworker-server/src/main/java/com/aiworker/workflow/telemetry/TelemetryCategory.java`
- Create: `aiworker-server/src/main/java/com/aiworker/workflow/telemetry/repository/RunTelemetryMapper.java`
- Create: `aiworker-server/src/main/java/com/aiworker/workflow/telemetry/RunTelemetryRecorder.java`
- Modify: `aiworker-server/src/main/java/com/aiworker/agent/AgentService.java` (`ChatResult` + `collectChatResult`)
- Modify: `aiworker-server/src/main/java/com/aiworker/workflow/runtime/AgentInvoker.java` (+`AgentInvocation`, default `invokeWithUsage`)
- Modify: `aiworker-server/src/main/java/com/aiworker/workflow/runtime/DefaultAgentInvoker.java`
- Modify: `aiworker-server/src/main/java/com/aiworker/workflow/runtime/StepResult.java` (+`StepUsage`)
- Modify: `aiworker-server/src/main/java/com/aiworker/workflow/runtime/AgentStepExecutor.java`
- Modify: `aiworker-server/src/main/java/com/aiworker/agent/graph/executor/ToolExecutionExecutor.java` (optional recorder hook)
- Modify: `aiworker-server/src/main/java/com/aiworker/workflow/quality/QualityGateEvaluator.java` (GATE telemetry)
- Modify: `aiworker-server/src/main/java/com/aiworker/workflow/runtime/DagWorkflowStore.java` (RUN telemetry; step token write-through)
- Test: `aiworker-server/src/test/java/com/aiworker/workflow/telemetry/RunTelemetryRecorderTest.java`
- Test: `aiworker-server/src/test/java/com/aiworker/workflow/runtime/AgentInvocationUsageTest.java`

**Interfaces (Consumes/Produces):**
- `TelemetryCategory { RUN, LLM, TOOL, GATE }`.
- `RunTelemetryRecorder.recordLlm(long runId, long workspaceId, String nodeName, String provider, String model, UsageTokens tokens, long durationMs, String errorType, String errorMessage)`; `recordTool(String conversationId, String toolName, String argsHash, long durationMs, boolean success, String errorType)`; `recordGate(WorkflowLease lease, String nodeName, String gateId, String gateName, String stage, String outcome, long durationMs)`; `recordRun(WorkflowLease lease, String state, long totalMs, long queueWaitMs)`.
- `RunTelemetryRecorder` parses `wf-run-<runId>-step-<node>-` conversation ids for tool attribution; non-workflow conversations are ignored.
- `StepResult` gains `StepUsage usage` (nullable); factories pass `null`.
- `AgentInvoker.invokeWithUsage` default delegates to `invoke` with zero usage.

**Telemetry DDL (H2):**

```sql
CREATE TABLE aiworker_workflow_run_telemetry (
    id BIGINT NOT NULL PRIMARY KEY,
    workspace_id BIGINT NOT NULL,
    run_id BIGINT NOT NULL,
    category VARCHAR(16) NOT NULL,
    node_name VARCHAR(128),
    attempt_no INTEGER,
    rework_no INTEGER,
    tool_name VARCHAR(200),
    args_hash VARCHAR(64),
    gate_id BIGINT,
    gate_name VARCHAR(128),
    phase VARCHAR(32),
    provider VARCHAR(100),
    model VARCHAR(200),
    prompt_tokens BIGINT NOT NULL,
    completion_tokens BIGINT NOT NULL,
    cache_read_tokens BIGINT NOT NULL,
    cache_write_tokens BIGINT NOT NULL,
    reasoning_tokens BIGINT NOT NULL,
    duration_ms BIGINT NOT NULL,
    state VARCHAR(24),
    error_type VARCHAR(64),
    error_message VARCHAR(500),
    cost_amount DECIMAL(18,6),
    cost_status VARCHAR(16),
    currency VARCHAR(16),
    price_version_id BIGINT,
    create_time TIMESTAMP WITH TIME ZONE NOT NULL
);
CREATE INDEX idx_telemetry_run ON aiworker_workflow_run_telemetry (run_id, category);
CREATE INDEX idx_telemetry_ws_time ON aiworker_workflow_run_telemetry (workspace_id, create_time);
```

- [x] **Step 1: Write failing recorder tests** — attribution (`wf-run-42-step-build-abc` → run 42, node `build`), unknown prefix ignored, error text masked (`api_key=xxx` → `api_key=***`) and truncated to 500, TOOL rows never store raw args (only hash).
- [x] **Step 2: Verify red**, then implement entity/mapper/recorder.
- [x] **Step 3: Write failing usage-plumbing tests** — `AgentInvocationUsageTest`: a stub invoker returning `AgentInvocation("ok", 10, 5, 2, 1, 3, "m", "p")` makes `AgentStepExecutor.run` return `StepResult.usage()` with those values and one `LLM` telemetry row; `DefaultAgentInvoker.invokeWithUsage` maps `ChatResult` cache/reasoning (new record components) unchanged.
- [x] **Step 4: Implement plumbing** — extend `ChatResult` with a 5-arg compatibility constructor; populate `collectChatResult` from `_usage_final`; extend `AgentInvoker`/`DefaultAgentInvoker`; extend `StepResult`; in `AgentStepExecutor` time the call and call `recorder.recordLlm(...)`; in `DagWorkflowStore` step-complete write `token_input=usage.promptTokens`, `token_output=usage.completionTokens`.
- [x] **Step 5: Tool and gate hooks** — in `ToolExecutionExecutor.executeSingleTool` success/failure paths, `@Autowired(required=false) RunTelemetryRecorder` null-safe call with `sha256(args)` and measured duration; in `QualityGateEvaluator` (ObjectProvider to keep existing constructors) record GATE rows. Focused tests.
- [x] **Step 6: RUN row at finish** — `DagWorkflowStore.finish` records RUN telemetry (total = completed-start, queueWait = started-createTime) via optional provider; never fails the run on telemetry errors (log and continue).

---

### Task 8.3: Run Cost Computation and Multi-dimensional Reports

**Files:**
- Create: `V218__workflow_run_cost.sql` (H2/MySQL/Kingbase)
- Create: `com/aiworker/cost/model/RunCostEntity.java`, `repository/RunCostMapper.java`
- Create: `com/aiworker/cost/RunCostService.java`, `com/aiworker/cost/CostReportService.java`
- Create: `com/aiworker/cost/api/CostReportController.java`
- Modify: `DagWorkflowStore.finish` (optional `RunCostService.compute(runId)` after RUN row; failures logged, run unaffected)
- Test: `RunCostServiceTest`, `CostReportServiceTest`

**Interfaces (Produces):**
- `void RunCostService.compute(long runId)` — idempotent; reads LLM telemetry, resolves price per row at `create_time`, updates telemetry cost columns, upserts `aiworker_workflow_run_cost`.
- Status roll-up: any unpriced LLM row ⇒ `UNKNOWN` and `total_amount=NULL`; all priced ⇒ `ESTIMATED`; no LLM rows ⇒ `ESTIMATED`, total 0.
- `CostReportService.report(long workspaceId, CostReportQuery q)` with dimension enum `DAY|WORKFLOW|RUN|NODE|PROVIDER_MODEL`.
- REST: `GET /api/v1/cost/reports`, `GET /api/v1/cost/runs/{runId}`, `POST /api/v1/cost/runs/{runId}/recompute` (admin).

**DDL (H2):**

```sql
CREATE TABLE aiworker_workflow_run_cost (
    id BIGINT NOT NULL PRIMARY KEY,
    workspace_id BIGINT NOT NULL,
    workflow_id BIGINT NOT NULL,
    run_id BIGINT NOT NULL,
    currency VARCHAR(16),
    cost_status VARCHAR(16) NOT NULL,
    prompt_tokens BIGINT NOT NULL,
    completion_tokens BIGINT NOT NULL,
    cache_read_tokens BIGINT NOT NULL,
    cache_write_tokens BIGINT NOT NULL,
    reasoning_tokens BIGINT NOT NULL,
    input_amount DECIMAL(18,6),
    output_amount DECIMAL(18,6),
    cache_read_amount DECIMAL(18,6),
    cache_write_amount DECIMAL(18,6),
    reasoning_amount DECIMAL(18,6),
    total_amount DECIMAL(18,6),
    unpriced_tokens BIGINT NOT NULL,
    computed_at TIMESTAMP WITH TIME ZONE NOT NULL
);
CREATE UNIQUE INDEX uk_run_cost ON aiworker_workflow_run_cost (run_id);
CREATE INDEX idx_run_cost_ws ON aiworker_workflow_run_cost (workspace_id, computed_at);
CREATE INDEX idx_run_cost_wf ON aiworker_workflow_run_cost (workflow_id);
```

- [x] **Step 1: Write failing cost tests** — estimated sum across two models; one model without price ⇒ `UNKNOWN` + null total + `unpricedTokens` equals that model's tokens; recompute is idempotent (second run updates, no duplicate row); cross-workspace run id rejected as not found with actual id in message.
- [x] **Step 2: Verify red**, implement service, then Step 3 report tests: grouping by day/workflow/run/node/provider_model, unknown excluded from amounts but included in `unknownRuns`/`unpricedTokens`, workspace filter enforced, invalid dimension message includes the value.
- [x] **Step 4: Implement controller + recompute; focused tests green.**

---

### Task 8.4: Run Evaluation and Suggestion Generation

**Files:**
- Create: `V219__workflow_run_evaluation.sql` (H2/MySQL/Kingbase)
- Create: `com/aiworker/workflow/evaluation/model/RunEvaluationEntity.java`, `RunSuggestionEntity.java`
- Create: `com/aiworker/workflow/evaluation/repository/RunEvaluationMapper.java`, `RunSuggestionMapper.java`
- Create: `com/aiworker/workflow/evaluation/RunEvaluationService.java`, `SuggestionEngine.java`
- Create: `com/aiworker/workflow/evaluation/api/RunEvaluationController.java`
- Test: `RunEvaluationServiceTest`, `SuggestionEngineTest`

**Interfaces (Produces):**
- `RunEvaluationService.evaluate(long workspaceId, long runId, Long actorId)` → evaluation + suggestions; audit `run.evaluation.completed` with score and suggestion count.
- `SuggestionEngine.generate(EvaluationInputs inputs)` → `List<SuggestedChange>`; types `NODE_POLICY_UPDATE`, `ROLE_PROMPT_APPEND`, `GATE_ADD`, `GATE_REMOVE`.
- Metrics JSON keys exactly: `controlFlow`, `duration`, `toolWaste`, `tokenEfficiency`, `errorRecovery`, `deliveryCompleteness`, each with `score` 0–100 and documented sub-keys.
- REST: `POST /api/v1/workflows/runs/{runId}/evaluate`, `GET /api/v1/workflows/runs/{runId}/evaluation`, `GET /api/v1/evaluations/{id}` (admin).

**DDL (H2):**

```sql
CREATE TABLE aiworker_workflow_run_evaluation (
    id BIGINT NOT NULL PRIMARY KEY,
    workspace_id BIGINT NOT NULL,
    workflow_id BIGINT NOT NULL,
    run_id BIGINT NOT NULL,
    revision_id BIGINT,
    metrics_json TEXT NOT NULL,
    findings_json TEXT NOT NULL,
    overall_score DECIMAL(6,2) NOT NULL,
    created_by BIGINT,
    create_time TIMESTAMP WITH TIME ZONE NOT NULL
);
CREATE INDEX idx_eval_run ON aiworker_workflow_run_evaluation (run_id, create_time);
CREATE TABLE aiworker_workflow_run_suggestion (
    id BIGINT NOT NULL PRIMARY KEY,
    evaluation_id BIGINT NOT NULL,
    workspace_id BIGINT NOT NULL,
    workflow_id BIGINT NOT NULL,
    run_id BIGINT NOT NULL,
    type VARCHAR(32) NOT NULL,
    target_json TEXT NOT NULL,
    payload_json TEXT NOT NULL,
    rationale VARCHAR(500) NOT NULL,
    status VARCHAR(16) NOT NULL,
    applied_revision_id BIGINT,
    applied_by BIGINT,
    applied_at TIMESTAMP WITH TIME ZONE,
    create_time TIMESTAMP WITH TIME ZONE NOT NULL
);
CREATE INDEX idx_suggestion_eval ON aiworker_workflow_run_evaluation (id);
CREATE INDEX idx_suggestion_ws_status ON aiworker_workflow_run_suggestion (workspace_id, status);
```

- [x] **Step 1: Write failing metric tests** — control flow counts from steps/attempts (retries = ΣattemptNo−1, reworks = currentReworkNo), duration queue wait/total/slowest node, tool waste rate from TOOL telemetry (failed + duplicate args hash), token efficiency tokens per succeeded node + cache ratio, error recovery = recovered failed attempts / failed attempts, delivery completeness = required artifacts present + before_publish gate passed + requirement delivery merged.
- [x] **Step 2: Write failing suggestion tests** — retries≥2 ⇒ `NODE_POLICY_UPDATE` targeting that node (payload raises maxAttempts by rule); tool failure rate ≥30% with ≥5 calls ⇒ `ROLE_PROMPT_APPEND`; incomplete delivery with no before_publish gate ⇒ `GATE_ADD`; gate timed out in current run ⇒ `GATE_REMOVE`; no finding ⇒ no suggestion; each carries evidence ids.
- [x] **Step 3: Implement evaluator + engine + persistence + audit; focused tests green.**

---

### Task 8.5: Apply / Roll Back Suggestions

**Files:**
- Create: `com/aiworker/workflow/evaluation/SuggestionApplyService.java`
- Create: `com/aiworker/workflow/evaluation/api/SuggestionController.java`
- Modify: `com/aiworker/workflow/service/WorkflowService.java` (add `publishGraph(workflowId, workspaceId, publisherId, graphJson, note)` extracted from `publish` so the suggestion path reuses compile+revision insert)
- Test: `SuggestionApplyServiceTest`

**Rules:**
- Graph suggestions (`NODE_POLICY_UPDATE`, `ROLE_PROMPT_APPEND`) patch the latest revision graph, recompile via `WorkflowCompiler` with a workspace-scoped `PublishContext`, insert revision N+1, repoint `latest_revision_id`; `payload_json` stores both patch and pre-image graph for rollback.
- Gate suggestions (`GATE_ADD`, `GATE_REMOVE`) insert or toggle `aiworker_agent_quality_gate` rows bound to the target node's agent; pre-image stored for rollback; no revision.
- Apply/rollback are idempotent-safe: status transitions `proposed→applied`, `applied→rolled_back`; repeated apply returns current state without new revisions.
- Audit actions: `workflow.suggestion.applied`, `workflow.suggestion.rolled_back`, detail carries workflowId, runId, suggestionId, revision ids.
- Cross-workspace workflow/suggestion → not found with real ids.

- [x] **Step 1: Write failing apply tests** — node policy apply produces revision N+1 with patched `steps[].maxAttempts` and keeps `latest_revision_id`; rollback produces revision N+2 whose graph equals pre-image; gate add creates one enabled gate row; gate rollback disables it; repeated apply does not create a second revision; cross-workspace denied.
- [x] **Step 2: Verify red; extract `publishGraph` without changing existing `publish` behavior (existing WorkflowService tests stay green).**
- [x] **Step 3: Implement apply/rollback + controller; focused tests green.**

---

### Task 8.6: Acceptance and Full Regression

**Files:**
- Create: `aiworker-server/src/test/java/com/aiworker/cost/Phase8CostEvaluationAcceptanceTest.java`
- Modify: `docs/superpowers/plans/2026-12-02-loopforge-full-alignment-plan.md` (row 8)
- Modify: this plan (checkboxes + execution record)

**Acceptance scenarios (one test class, real HTTP):**
1. Seed price version; run a two-node DAG through `StubAgentInvoker` returning usage ⇒ telemetry rows LLM/RUN/TOOL, step token columns non-zero, run cost `estimated` and totals match calculator.
2. Run with a model lacking price ⇒ run cost `unknown`, `total_amount` null, `unpricedTokens > 0`.
3. `POST /evaluate` ⇒ six metric blocks, overall score, at least one suggestion with rationale; evaluation + suggestion rows audited.
4. Apply the node-policy suggestion ⇒ new revision with patched node; rollback ⇒ another revision matching pre-image; both audits present.
5. Cross-workspace read ⇒ 404 semantics; anonymous ⇒ 401.

- [x] **Step 1: Write the acceptance test; run it red, then wire remaining glue until green (1/1).**
- [x] **Step 2: Focused regression** for all Phase 8 test classes.
- [x] **Step 3: Full regression**

```bash
export JAVA_HOME="/d/Software Install Package/Java/jdk-21"
cd "D:/projectFile/myProject/AIWorker" && mvn -pl aiworker-server -am test > /tmp/p8-full.log 2>&1; echo "MVN_EXIT=$?"
```

Expected: `BUILD SUCCESS`, `Failures: 0, Errors: 0`, `MVN_EXIT=0`.
- [x] **Step 4: Update roadmap row 8 and append execution record with real counts; no commit.**

---

## Execution Record (2026-12-03)

| Item | Evidence |
|---|---|
| 8.1 Price versions + calculator | `PriceVersionServiceTest` / `CostCalculatorTest` focused green (JDK 21) |
| 8.2 Unified telemetry | `AgentInvocationUsageTest` / `RunTelemetryRecorderTest` focused green; `queue_wait_ms` NOT NULL honored |
| 8.3 Run cost + reports | `RunCostServiceTest` / `CostReportServiceTest` focused green; recompute idempotent |
| 8.4 Evaluation + suggestions | `RunEvaluationServiceTest` focused green; six metric blocks + four suggestion rules |
| 8.5 Apply / rollback | `SuggestionApplyServiceTest` 9/9, `MVN_EXIT=0`; workflow subset (`WorkflowControllerTest`, `SuggestionApplyServiceTest`, `WorkflowResumeControllerTest`, `WorkflowEventServiceTest`) 26/26, exit 0 |
| 8.6 Acceptance | `Phase8CostEvaluationAcceptanceTest` 5/5, `MVN_EXIT=0` (real HTTP, H2 + `db/migration/h2`, V219 applied automatically) |
| Full regression | `mvn -pl aiworker-server -am test` → `Tests run: 5219, Failures: 0, Errors: 0, Skipped: 69`, `BUILD SUCCESS`, **`MVN_EXIT=0`** (12:35 min, 2026-12-03T19:41) |

Fixes captured during acceptance:
- `RHttpStatusAdvice` derives the wire status from `R.code`, so controllers now use `R.fail(404|400|409, msg)` inside the matching `ResponseEntity` status. A foreign-workspace evaluate previously returned HTTP 500 with a 404 message.
- v2 graph contract enforced in the fixture: steps need `mode.type:"agent"` (`sequential` is not a v2 node kind) and at least one `success`/`conditional` edge (`dag.no_edges`).

No commit or push performed (project rule).

---

## Risks and Known Limits

| Risk | Handling |
|---|---|
| Team-node token usage may not carry `wf-run-` conversation prefix | LLM telemetry covers agent steps; team child usage documented as follow-up, evaluation falls back to run-level tokens |
| One telemetry row per tool call adds write load | Only workflow-run conversations are recorded; args stored as hash |
| Cost computed at finish may miss late team telemetry | `POST /cost/runs/{runId}/recompute` is idempotent; finish failure never fails the run |
| Gate suggestions mutate agent-level gates shared by other workflows | Suggestion rationale names the agent; apply/rollback audited with before-image |
| Evaluation thresholds drift | Thresholds are `@Value` properties with production defaults |
