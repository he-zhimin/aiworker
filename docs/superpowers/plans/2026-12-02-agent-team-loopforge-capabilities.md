# Agent Team × LoopForge Capabilities Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Add LoopForge-grade execution, reliability, governance, and ecosystem capabilities to AIWorker without replacing its existing channels, authentication/RBAC, ACP runtime, tools, skills, memory, approvals, audit, or desktop bridge.

**Architecture:** Keep AIWorker's current runtime and product surfaces intact. Agent Team becomes an additive orchestration layer over shared platform services: workflow/artifact contracts, sandbox execution, workspace checkpoints, fenced run leases, cost accounting, MCP server, and outbound Runner. Every new capability is feature-flagged and degrades to the existing behavior when disabled.

**Tech Stack:** Java 21, Spring Boot 3.5, Spring AI 1.1.8, MyBatis-Plus, Flyway (H2/MySQL/Kingbase), docker-java, Testcontainers, Vue 3 + TypeScript, Playwright.

**Spec:** `docs/superpowers/plans/2026-11-26-aiworker-optimization-roadmap.md` plus the approved direction in this conversation: Agent Team is an orchestration layer, not a replacement runtime.

## Global Constraints

- Java 21 is mandatory; backend verification uses `D:\Software Install Package\Java\jdk-21`.
- Do not add JPA. New persistence uses MyBatis-Plus and Flyway.
- Every new migration must have H2, MySQL, and Kingbase variants and be idempotent where the dialect requires it.
- New migrations start at **V203**; applied migrations must not be edited.
- Do not introduce Redis, Kafka, RabbitMQ, Elasticsearch, or a vector database in this plan.
- All new capabilities default to disabled or preserve legacy behavior through `aiworker.<module>.*` flags.
- Encoding/execution capabilities must degrade clearly when Docker or a Runner is unavailable; never fail silently.
- Preserve existing API shapes, SSE event names, channel behavior, workspace ownership checks, and audit semantics unless a task explicitly extends them.
- Do not commit unless the user explicitly requests it.
- Backend verification must run with JDK 21 and report the real Maven exit code.
- Frontend changes, when introduced, must pass `pnpm lint:check`, `pnpm test`, and `pnpm build`.

---

## Architecture Layers

```text
Existing AIWorker surfaces (WebChat, IM channels, Desktop, SDK)
                         |
                         v
Agent Team / Workflow orchestration (roles, task board, rejectTo, gates)
                         |
                         v
Shared platform services
  - Workflow + artifact contracts
  - Sandbox execution
  - Workspace checkpoint/restore
  - Fenced run lease + event replay
  - Approval + audit + cost
  - MCP server + Runner
                         |
                         v
Existing AIWorker runtime (ACP, tools, skills, memory, providers)
```

---

### Task 1: Workflow Execution and Artifact Contract Foundation

**Files:**
- Create: `aiworker-server/src/main/java/com/aiworker/workflow/artifact/ArtifactContract.java`
- Create: `aiworker-server/src/main/java/com/aiworker/workflow/artifact/ArtifactContractValidator.java`
- Create: `aiworker-server/src/test/java/com/aiworker/workflow/artifact/ArtifactContractValidatorTest.java`
- Modify: `aiworker-server/src/main/java/com/aiworker/workflow/compiler/ir/WorkflowStep.java`
- Modify: `aiworker-server/src/main/java/com/aiworker/workflow/compiler/WorkflowParser.java`
- Modify: `aiworker-server/src/main/java/com/aiworker/workflow/compiler/WorkflowSchemaValidator.java`
- Modify: `aiworker-server/src/main/java/com/aiworker/workflow/runtime/WorkflowRunContext.java`
- Modify: `aiworker-server/src/test/java/com/aiworker/workflow/compiler/WorkflowCompilerTest.java`

**Interfaces:**
- Consumes: existing workflow JSON, `WorkflowGraph`, `WorkflowStep`, `WorkflowRunContext`.
- Produces: `ArtifactContract`, `ArtifactContractValidator.validate(String, ArtifactContract)`, extended `WorkflowStep` fields `rejectTo`, `maxAttempts`, `maxReworks`, `artifactContract`.

- [x] **Step 1: Write failing artifact-contract tests**

```java
class ArtifactContractValidatorTest {
    private final ArtifactContractValidator validator = new ArtifactContractValidator(new ObjectMapper());

    @Test
    void acceptsJsonContainingRequiredFields() {
        ArtifactContract contract = new ArtifactContract("json", List.of("summary", "score"), 64_000);
        ValidationResult result = validator.validate("{\"summary\":\"ok\",\"score\":9}", contract);
        assertTrue(result.valid());
    }

    @Test
    void rejectsMissingRequiredField() {
        ArtifactContract contract = new ArtifactContract("json", List.of("summary", "score"), 64_000);
        ValidationResult result = validator.validate("{\"summary\":\"ok\"}", contract);
        assertFalse(result.valid());
        assertEquals("missing_field:score", result.errorCode());
    }
}
```

- [x] **Step 2: Run the focused test and confirm failure**

```bash
JAVA_HOME="/d/Software Install Package/Java/jdk-21" mvn -pl aiworker-server -am -Dtest=ArtifactContractValidatorTest test
```

Expected: FAIL because `ArtifactContract` and `ArtifactContractValidator` do not exist.

- [x] **Step 3: Implement the contract and validator**

```java
public record ArtifactContract(String contentType, List<String> requiredFields, long maxBytes) {
    public ArtifactContract {
        requiredFields = requiredFields == null ? List.of() : List.copyOf(requiredFields);
    }
}
```

```java
@Component
public class ArtifactContractValidator {
    private final ObjectMapper objectMapper;

    public ArtifactContractValidator(ObjectMapper objectMapper) { this.objectMapper = objectMapper; }

    public ValidationResult validate(String content, ArtifactContract contract) {
        if (contract == null) return ValidationResult.ok();
        if (content == null) return ValidationResult.error("empty_content");
        if (content.getBytes(StandardCharsets.UTF_8).length > contract.maxBytes()) {
            return ValidationResult.error("artifact_too_large");
        }
        if (!"json".equals(contract.contentType())) {
            return ValidationResult.ok();
        }
        try {
            JsonNode node = objectMapper.readTree(content);
            for (String field : contract.requiredFields()) {
                if (!node.hasNonNull(field)) return ValidationResult.error("missing_field:" + field);
            }
            return ValidationResult.ok();
        } catch (Exception e) {
            return ValidationResult.error("invalid_json");
        }
    }

    public record ValidationResult(boolean valid, String errorCode) {
        public static ValidationResult ok() { return new ValidationResult(true, null); }
        public static ValidationResult error(String code) { return new ValidationResult(false, code); }
    }
}
```

- [x] **Step 4: Extend `WorkflowStep` without breaking existing constructors**

```java
public record WorkflowStep(
        String name,
        String agentName,
        Long agentId,
        String promptTemplate,
        StepMode mode,
        Integer timeoutSecs,
        ErrorMode errorMode,
        String outputVar,
        String outputContentType,
        String rejectTo,
        Integer maxAttempts,
        Integer maxReworks,
        ArtifactContract artifactContract
) {
    public WorkflowStep(String name, String agentName, Long agentId, String promptTemplate,
                        StepMode mode, Integer timeoutSecs, ErrorMode errorMode,
                        String outputVar, String outputContentType) {
        this(name, agentName, agentId, promptTemplate, mode, timeoutSecs, errorMode,
                outputVar, outputContentType, null, null, null, null);
    }
}
```

- [x] **Step 5: Parse and validate the new fields**

Add parser support for `rejectTo`, `maxAttempts`, `maxReworks`, and `artifactContract`. Add schema rules:
- `rejectTo` must be blank or reference an earlier step name.
- `rejectTo` cannot reference the current step.
- `maxAttempts` and `maxReworks` must be between `1` and `20` when present.
- `artifactContract.contentType` must be `text` or `json`.
- `artifactContract.maxBytes` must be between `1` and `1_048_576`.

```java
@Test
void parsesRejectToAndArtifactContract() {
    WorkflowGraph graph = parser.parse("""
        {"steps":[{"name":"draft","agentName":"writer","mode":{"type":"sequential"}},
                  {"name":"review","agentName":"reviewer","mode":{"type":"sequential"},
                   "rejectTo":"draft","maxAttempts":3,"maxReworks":2,
                   "artifactContract":{"contentType":"json","requiredFields":["verdict"],"maxBytes":65536}}]}
        """);
    assertEquals("draft", graph.steps().get(1).rejectTo());
    assertEquals(3, graph.steps().get(1).maxAttempts());
    assertEquals(List.of("verdict"), graph.steps().get(1).artifactContract().requiredFields());
}
```

- [x] **Step 6: Add lineage fields to `WorkflowRunContext`**

Add optional `conversationId`, `parentRunId`, and `agentId` fields with a backward-compatible constructor. `branchSnapshot()` must copy these values so fan-out branches retain lineage.

- [x] **Step 7: Run focused tests**

```bash
JAVA_HOME="/d/Software Install Package/Java/jdk-21" mvn -pl aiworker-server -am -Dtest=ArtifactContractValidatorTest,WorkflowCompilerTest test
```

Expected: PASS.

- [ ] **Step 8: Run backend verification**

```bash
JAVA_HOME="/d/Software Install Package/Java/jdk-21" mvn -B -ntp verify
```

Expected: exit code 0; no regression in existing workflow tests.

---

### Task 2: Docker Sandbox Execution Framework

**Files:**
- Modify: `pom.xml`
- Modify: `aiworker-server/pom.xml`
- Create: `aiworker-server/src/main/java/com/aiworker/sandbox/SandboxService.java`
- Create: `aiworker-server/src/main/java/com/aiworker/sandbox/SandboxExecRequest.java`
- Create: `aiworker-server/src/main/java/com/aiworker/sandbox/SandboxExecResult.java`
- Create: `aiworker-server/src/main/java/com/aiworker/sandbox/SandboxProperties.java`
- Create: `aiworker-server/src/main/java/com/aiworker/sandbox/DockerSandboxService.java`
- Create: `aiworker-server/src/main/java/com/aiworker/sandbox/SandboxAutoConfiguration.java`
- Create: `aiworker-server/src/main/resources/docker/sandbox/Dockerfile`
- Create: `aiworker-server/src/test/java/com/aiworker/sandbox/DockerSandboxServiceTest.java`
- Modify: `aiworker-server/src/main/java/com/aiworker/tool/builtin/ShellExecuteTool.java`
- Modify: `aiworker-server/src/main/resources/application.yml`

**Interfaces:**
- Consumes: `WorkspacePathGuard.getWorkingDirectory(ctx)`, existing shell validation and approval flow.
- Produces: `SandboxService.execute(SandboxExecRequest)` returning `SandboxExecResult`.

- [x] **Step 1: Add dependencies**

```xml
<dependency>
    <groupId>com.github.docker-java</groupId>
    <artifactId>docker-java-core</artifactId>
    <version>3.4.2</version>
</dependency>
<dependency>
    <groupId>com.github.docker-java</groupId>
    <artifactId>docker-java-transport-httpclient5</artifactId>
    <version>3.4.2</version>
</dependency>
```

- [x] **Step 2: Write the sandbox service contract**

```java
public interface SandboxService {
    SandboxExecResult execute(SandboxExecRequest request);
}
```

```java
public record SandboxExecRequest(String command, Path workingDirectory, int timeoutSeconds,
                                 long memoryBytes, long cpuQuota, int pidsLimit) {}
public record SandboxExecResult(int exitCode, String stdout, String stderr, boolean timedOut) {}
```

- [x] **Step 3: Write failing Docker sandbox tests with a mocked `DockerClient`**

Assert:
- container is created with non-root user, `CapDrop.ALL`, read-only root, `/workspace` and `/tmp` writable;
- workspace directory is bind-mounted;
- command runs through `execCreateCmd`/`execStartCmd`;
- timeout destroys the container;
- container removal (`removeContainerCmd`) is called in `finally`; the exec inspection is read-only.

- [x] **Step 4: Implement `DockerSandboxService`**

Use one container per command. Set labels `aiworker.sandbox=true` and a unique run id. Bind mount the validated workspace path to `/workspace`. Apply memory, CPU, PID, network, and user limits from `SandboxProperties`. Destroy the container in `finally`.

- [x] **Step 5: Add the sandbox Dockerfile**

```dockerfile
FROM eclipse-temurin:21-jre
RUN useradd --create-home --uid 10001 aiworker
USER aiworker
WORKDIR /workspace
ENTRYPOINT ["sleep", "infinity"]
```

- [x] **Step 6: Integrate `ShellExecuteTool` behind a default-off flag**

Preserve the existing two-argument constructor for tests. Add an optional `SandboxService` constructor or setter. When `aiworker.sandbox.enabled=true`, call `sandboxService.execute(...)`; otherwise run the existing `ProcessBuilder` path unchanged.

- [x] **Step 7: Add configuration and degradation warning**

```yaml
aiworker:
  sandbox:
    enabled: ${AIWORKER_SANDBOX_ENABLED:false}
    image: ${AIWORKER_SANDBOX_IMAGE:aiworker-sandbox:21}
    memory-bytes: ${AIWORKER_SANDBOX_MEMORY_BYTES:1073741824}
    cpu-quota: ${AIWORKER_SANDBOX_CPU_QUOTA:100000}
    pids-limit: ${AIWORKER_SANDBOX_PIDS_LIMIT:256}
```

When enabled but Docker is unavailable, log a clear WARN and return a structured tool error; do not silently execute on the host.

- [ ] **Step 8: Run focused and full verification**

```bash
JAVA_HOME="/d/Software Install Package/Java/jdk-21" mvn -pl aiworker-server -am -Dtest=DockerSandboxServiceTest,ShellExecuteToolShellSelectionTest test
JAVA_HOME="/d/Software Install Package/Java/jdk-21" mvn -B -ntp verify
```

Expected: PASS; legacy host execution remains unchanged when the flag is false.

---

### Task 3: Workspace Checkpoint and Restore

**Files:**
- Create: `aiworker-server/src/main/java/com/aiworker/workspace/checkpoint/WorkspaceCheckpointService.java`
- Create: `aiworker-server/src/main/java/com/aiworker/workspace/checkpoint/WorkspaceCheckpointController.java`
- Create: `aiworker-server/src/main/java/com/aiworker/workspace/checkpoint/WorkspaceCheckpointEntity.java`
- Create: `aiworker-server/src/main/java/com/aiworker/workspace/checkpoint/WorkspaceCheckpointMapper.java`
- Create: `aiworker-server/src/main/java/com/aiworker/workspace/checkpoint/CheckpointStorage.java`
- Create: `aiworker-server/src/main/java/com/aiworker/workspace/checkpoint/FileSystemCheckpointStorage.java`
- Create: `aiworker-server/src/test/java/com/aiworker/workspace/checkpoint/WorkspaceCheckpointServiceTest.java`
- Create: `aiworker-server/src/main/resources/db/migration/h2/V203__workspace_checkpoint.sql`
- Create: `aiworker-server/src/main/resources/db/migration/mysql/V203__workspace_checkpoint.sql`
- Create: `aiworker-server/src/main/resources/db/migration/kingbase/V203__workspace_checkpoint.sql`
- Modify: `aiworker-server/src/main/resources/application.yml`

**Interfaces:**
- Consumes: validated workspace base path, conversation ownership, existing workspace role annotations.
- Produces: `createCheckpoint`, `listCheckpoints`, `restoreCheckpoint`, `deleteCheckpoint`.

- [ ] **Step 1: Write failing checkpoint round-trip test**

```java
@Test
void snapshotRestorePreservesFileHashes() throws Exception {
    Path workspace = tempDir.resolve("workspace");
    Files.createDirectories(workspace.resolve("src"));
    Files.writeString(workspace.resolve("src/App.java"), "class App {}");
    String before = sha256(workspace.resolve("src/App.java"));

    Checkpoint checkpoint = service.createCheckpoint(42L, 7L, workspace);
    Files.writeString(workspace.resolve("src/App.java"), "class Broken {}");
    service.restoreCheckpoint(42L, 7L, checkpoint.id());

    assertEquals(before, sha256(workspace.resolve("src/App.java")));
}
```

- [ ] **Step 2: Run the test and confirm failure**

```bash
JAVA_HOME="/d/Software Install Package/Java/jdk-21" mvn -pl aiworker-server -am -Dtest=WorkspaceCheckpointServiceTest test
```

Expected: FAIL because the service does not exist.

- [ ] **Step 3: Add the migration**

Create `aiworker_workspace_checkpoint` with `id`, `conversation_id`, `workspace_id`, `storage_path`, `sha256`, `size_bytes`, `file_count`, `created_by`, `create_time`, `deleted`.

- [ ] **Step 4: Implement safe tar.gz storage**

Reject absolute paths, `..` segments, symlinks, and entries larger than 512 MB. Store archives under a configured checkpoint root outside the workspace. Compute SHA-256 while writing and verify before restore.

- [ ] **Step 5: Implement restore atomically**

Restore into a temporary sibling directory, verify the archive hash, then swap directories. If any step fails, leave the original workspace untouched.

- [ ] **Step 6: Add ownership-checked API**

```text
POST   /api/v1/conversations/{conversationId}/checkpoints
GET    /api/v1/conversations/{conversationId}/checkpoints
POST   /api/v1/conversations/{conversationId}/checkpoints/{checkpointId}/restore
DELETE /api/v1/conversations/{conversationId}/checkpoints/{checkpointId}
```

- [ ] **Step 7: Run focused and full verification**

```bash
JAVA_HOME="/d/Software Install Package/Java/jdk-21" mvn -pl aiworker-server -am -Dtest=WorkspaceCheckpointServiceTest test
JAVA_HOME="/d/Software Install Package/Java/jdk-21" mvn -B -ntp verify
```

Expected: PASS; hash equality after restore; unsafe archives rejected.

---

### Task 4: Fenced Run Leases and Event Replay Reliability

**Files:**
- Modify: `aiworker-server/src/main/java/com/aiworker/channel/web/repository/ChatRunLeaseEntity.java`
- Modify: `aiworker-server/src/main/java/com/aiworker/channel/web/ChatRunLeaseService.java`
- Modify: `aiworker-server/src/main/java/com/aiworker/channel/web/ChatEventStore.java`
- Modify: `aiworker-server/src/main/java/com/aiworker/channel/web/ChatStreamTracker.java`
- Create: `aiworker-server/src/main/java/com/aiworker/channel/web/OrphanRunRecovery.java`
- Create: `aiworker-server/src/main/resources/db/migration/h2/V204__chat_run_fencing.sql`
- Create: `aiworker-server/src/main/resources/db/migration/mysql/V204__chat_run_fencing.sql`
- Create: `aiworker-server/src/main/resources/db/migration/kingbase/V204__chat_run_fencing.sql`
- Modify: `aiworker-server/src/test/java/com/aiworker/channel/web/ChatRunLeaseServiceTest.java`
- Modify: `aiworker-server/src/test/java/com/aiworker/channel/web/ChatStreamTrackerEventStoreTest.java`

**Interfaces:**
- Consumes: existing lease mapper, event store, SSE tracker.
- Produces: fenced lease token, monotonic event sequence, orphan failure event.

- [ ] **Step 1: Add failing regression test for event sequence reset**

Create two sequential runs in one conversation, enable the event store, and assert the second run's first persisted event has `seq >` the first run's last event.

- [ ] **Step 2: Fix sequence initialization**

Replace per-run `nextEventId = 0` with a value loaded from `ChatEventStore.maxSeq(conversationId) + 1` when a new `RunState` is created. Keep the in-memory counter for the lifetime of the run.

- [ ] **Step 3: Add fencing columns**

Add `generation BIGINT NOT NULL DEFAULT 0`, `fencing_token VARCHAR(64)`, and `run_id VARCHAR(128)` to `aiworker_chat_run_lease`.

- [ ] **Step 4: Implement fenced acquire/renew/release**

`tryAcquire` increments `generation` and returns a token. `renew` and `release` must include the expected generation and owner in the `WHERE` clause. A stale owner must receive `false` and stop streaming.

- [ ] **Step 5: Implement orphan recovery**

When a lease expires, `OrphanRunRecovery` marks the run failed with reason `instance_lost`, appends a terminal SSE event using the next global sequence, and only then deletes the stale lease.

- [ ] **Step 6: Run concurrency and replay tests**

```bash
JAVA_HOME="/d/Software Install Package/Java/jdk-21" mvn -pl aiworker-server -am -Dtest=ChatRunLeaseServiceTest,ChatRunLeaseDbTest,ChatEventStoreTest,ChatEventStoreDbTest,ChatStreamTrackerEventStoreTest test
JAVA_HOME="/d/Software Install Package/Java/jdk-21" mvn -B -ntp verify
```

Expected: 20 concurrent acquires produce one owner; stale fencing token cannot renew; replay is gap-free.

---

### Task 5: Agent Team Dynamic Orchestration and Quality Gates

**Files:**
- Create: `aiworker-server/src/main/java/com/aiworker/team/runtime/TeamTaskExecutionContract.java`
- Create: `aiworker-server/src/main/java/com/aiworker/team/runtime/TeamTaskArtifactGate.java`
- Modify: `aiworker-server/src/main/java/com/aiworker/team/model/TeamTaskEntity.java`
- Modify: `aiworker-server/src/main/java/com/aiworker/team/service/TeamTaskService.java`
- Modify: `aiworker-server/src/main/java/com/aiworker/team/service/TeamDispatchService.java`
- Modify: `aiworker-server/src/main/java/com/aiworker/workflow/runtime/WorkflowRunner.java`
- Modify: `aiworker-server/src/main/java/com/aiworker/workflow/runtime/WorkflowRunContext.java`
- Create: `aiworker-server/src/main/resources/db/migration/h2/V205__team_task_orchestration.sql`
- Create: `aiworker-server/src/main/resources/db/migration/mysql/V205__team_task_orchestration.sql`
- Create: `aiworker-server/src/main/resources/db/migration/kingbase/V205__team_task_orchestration.sql`
- Create: `aiworker-server/src/test/java/com/aiworker/team/service/TeamTaskOrchestrationTest.java`
- Modify: `aiworker-server/src/test/java/com/aiworker/workflow/runtime/WorkflowRunnerIntegrationTest.java`

**Interfaces:**
- Consumes: Task 1 contracts, existing team task state machine, existing approval service.
- Produces: reject/retry orchestration, artifact validation before completion, bounded rework.

- [ ] **Step 1: Add team-task orchestration columns**

Add `reject_to BIGINT`, `max_attempts INT`, `artifact_contract TEXT`, and `attempt_count INT` to `aiworker_team_task`.

- [ ] **Step 2: Write failing reject/retry tests**

```java
@Test
void reviewerCanRejectBackToImplementerWithinReworkLimit() {
    TeamTaskEntity review = reviewTaskRejectedBy("reviewer-1");
    service.rejectTask(review.getId(), "missing tests", review.getAssigneeAgentId());
    TeamTaskEntity implementation = service.getTask(review.getRejectTo());
    assertEquals("pending", implementation.getStatus());
    assertEquals(1, implementation.getAttemptCount());
}
```

- [ ] **Step 3: Implement `rejectTask`**

Only `in_review` tasks can be rejected. The target must be an earlier task in the same team. Increment the target's `attempt_count`; fail the run when `max_attempts` is exceeded. Record a team task event and announce the transition.

- [ ] **Step 4: Add artifact gate before task completion**

`TeamTaskArtifactGate` reads the task's `artifactContract`, validates the member's final output or attached artifact, and blocks completion with a readable reason when invalid.

- [ ] **Step 5: Add workflow `rejectTo` runtime support**

When a step fails contract validation and `rejectTo` is set, jump to the referenced earlier step, increment the rework counter, and re-execute. Enforce `maxReworks`; when exceeded, mark the run failed with `rework_limit_exceeded`.

- [ ] **Step 6: Run focused and full verification**

```bash
JAVA_HOME="/d/Software Install Package/Java/jdk-21" mvn -pl aiworker-server -am -Dtest=TeamTaskOrchestrationTest,WorkflowRunnerIntegrationTest test
JAVA_HOME="/d/Software Install Package/Java/jdk-21" mvn -B -ntp verify
```

Expected: reject/retry works; artifact mismatch blocks completion; rework limit terminates the run.

---

### Task 6: Cost Accounting and Governance Reports

**Files:**
- Create: `aiworker-server/src/main/java/com/aiworker/cost/ModelPriceEntity.java`
- Create: `aiworker-server/src/main/java/com/aiworker/cost/ModelPriceService.java`
- Create: `aiworker-server/src/main/java/com/aiworker/cost/CostService.java`
- Create: `aiworker-server/src/main/java/com/aiworker/cost/CostController.java`
- Create: `aiworker-server/src/main/resources/db/migration/h2/V206__model_cost_accounting.sql`
- Create: `aiworker-server/src/main/resources/db/migration/mysql/V206__model_cost_accounting.sql`
- Create: `aiworker-server/src/main/resources/db/migration/kingbase/V206__model_cost_accounting.sql`
- Modify: `aiworker-server/src/main/java/com/aiworker/workspace/conversation/TokenUsageService.java`
- Create: `aiworker-server/src/test/java/com/aiworker/cost/CostServiceTest.java`

**Interfaces:**
- Consumes: existing token usage rows, provider/model identifiers, message timestamps.
- Produces: cost aggregation by model/date/workspace/agent and CSV export.

- [ ] **Step 1: Write failing cost tests**

Cover price effective-date boundaries, unknown models returning `unpriced`, and CSV export.

- [ ] **Step 2: Add price and usage-cost tables**

`aiworker_model_price` stores provider, model, input/output price per million tokens, currency, effective-from/to. `aiworker_usage_cost` stores the computed cost and pricing version for each usage row.

- [ ] **Step 3: Implement time-correct pricing**

Match usage timestamp to the active price row. Unknown models are marked `unpriced`, never zero.

- [ ] **Step 4: Add API and CSV export**

```text
GET /api/v1/token-usage/cost?from=&to=&groupBy=model|date|workspace|agent
GET /api/v1/token-usage/cost/export?from=&to=&groupBy=...
```

- [ ] **Step 5: Run focused and full verification**

```bash
JAVA_HOME="/d/Software Install Package/Java/jdk-21" mvn -pl aiworker-server -am -Dtest=CostServiceTest,TokenUsageServiceAggregationTest test
JAVA_HOME="/d/Software Install Package/Java/jdk-21" mvn -B -ntp verify
```

Expected: PASS; unknown models are visible as `unpriced`.

---

### Task 7: MCP Server Endpoint

**Files:**
- Modify: `aiworker-server/pom.xml`
- Create: `aiworker-server/src/main/java/com/aiworker/mcp/server/McpProtocolController.java`
- Create: `aiworker-server/src/main/java/com/aiworker/mcp/server/McpToolRegistry.java`
- Create: `aiworker-server/src/main/java/com/aiworker/mcp/server/McpProtocolService.java`
- Create: `aiworker-server/src/test/java/com/aiworker/mcp/server/McpProtocolServiceTest.java`

**Interfaces:**
- Consumes: existing PAT/workspace authentication, tool registry, approval service, knowledge retrieval.
- Produces: MCP `initialize`, `tools/list`, `tools/call`, and notification handling over Streamable HTTP.

- [ ] **Step 1: Add MCP server dependency**

Use the Spring AI MCP server starter compatible with Spring AI 1.1.8 and exclude WebFlux if the starter pulls it in.

- [ ] **Step 2: Write protocol tests**

Assert `initialize` returns protocol version/capabilities, `tools/list` exposes only authorized tools, and `tools/call` routes through existing approval and audit services.

- [ ] **Step 3: Implement the protocol controller**

Reuse the existing security filter chain. Map MCP tool names to platform tool callbacks. Do not create a parallel permission model.

- [ ] **Step 4: Run interoperability and full verification**

```bash
JAVA_HOME="/d/Software Install Package/Java/jdk-21" mvn -pl aiworker-server -am -Dtest=McpProtocolServiceTest test
JAVA_HOME="/d/Software Install Package/Java/jdk-21" mvn -B -ntp verify
```

Expected: PASS; unauthorized tools are not listed or callable.

---

### Task 8: Outbound Runner

**Files:**
- Create: `aiworker-server/src/main/java/com/aiworker/runner/model/RunnerTaskEntity.java`
- Create: `aiworker-server/src/main/java/com/aiworker/runner/repository/RunnerTaskMapper.java`
- Create: `aiworker-server/src/main/java/com/aiworker/runner/service/RunnerTaskService.java`
- Create: `aiworker-server/src/main/java/com/aiworker/runner/controller/RunnerController.java`
- Create: `aiworker-server/src/main/resources/db/migration/h2/V207__runner_task.sql`
- Create: `aiworker-server/src/main/resources/db/migration/mysql/V207__runner_task.sql`
- Create: `aiworker-server/src/main/resources/db/migration/kingbase/V207__runner_task.sql`
- Create: `aiworker-runner/src/main/java/com/aiworker/runner/RunnerDaemon.java`
- Create: `aiworker-runner/src/test/java/com/aiworker/runner/RunnerDaemonTest.java`
- Modify: `pom.xml`

**Interfaces:**
- Consumes: sandbox service, run lease, event store, approval/audit services.
- Produces: outbound HTTPS long polling, task leasing, event replay after reconnect.

- [ ] **Step 1: Write failing runner lifecycle test**

Simulate claim → execute → report → reconnect → replay. Assert duplicate reports are idempotent.

- [ ] **Step 2: Add runner task persistence**

Store task id, run id, node id, payload ref, state, lease expiry, attempt count, and result ref.

- [ ] **Step 3: Implement server-side claim/heartbeat/report API**

```text
POST /api/v1/runner/tasks/claim
POST /api/v1/runner/tasks/{id}/heartbeat
POST /api/v1/runner/tasks/{id}/events
POST /api/v1/runner/tasks/{id}/complete
POST /api/v1/runner/tasks/{id}/fail
```

- [ ] **Step 4: Implement `RunnerDaemon`**

The daemon only makes outbound HTTPS requests. It claims work, executes through the sandbox service, batches events, and retries with exponential backoff.

- [ ] **Step 5: Run focused and full verification**

```bash
JAVA_HOME="/d/Software Install Package/Java/jdk-21" mvn -B -ntp verify
```

Expected: PASS; platform restart does not lose accepted runner events.

---

## Verification Gates

After every task:
1. Run the task's focused tests.
2. Run `mvn -B -ntp verify` with JDK 21.
3. Record the actual exit code and test counts.
4. Update the checkboxes in this plan.
5. Stop for review before starting the next task if the user requested checkpoints.

## Rollback Strategy

- Every new runtime capability is behind a default-off flag.
- Database migrations are additive only.
- Sandbox and Runner failures never silently fall back to host execution.
- Workflow contract fields are optional; old workflow JSON remains valid.
- Agent Team orchestration is additive; existing direct agent chat and team dispatch remain available.

## Self-Review

- All LoopForge gaps from the roadmap map to at least one task.
- Agent Team is positioned as orchestration, not a replacement runtime.
- Existing AIWorker surfaces and security boundaries are explicitly preserved.
- Each task has concrete files, interfaces, tests, and verification commands.
