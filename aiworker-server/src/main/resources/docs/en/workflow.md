# Workflow

::: tip Current status
Workflows now ship with a **canvas editor** and a **run workbench**: a v2 graph (edges, node kinds, retry/rework) can be authored visually, compiled, published, and started on demand; every run is replayable at `/runs/{runId}`.

For the full requirement → merge loop (code projects, delivery MRs, quality gates, cost, runners), see **[AI-Coding Delivery Loop](./loopforge)**.
:::

**What workflow is**: a way to compose multiple digital employees plus system actions (approval / channel dispatch / memory write) into a business process. Each step can be gated by the previous step's output, fan out in parallel, wait for human approval, or persist results into an employee's `MEMORY.md`. v2 graphs add explicit edges and richer node kinds.

**What workflow is not**:
- Not a replacement for ReAct / Plan-and-Execute — single-agent multi-turn reasoning still lives in those engines
- Not a 30-node Dify-style orchestrator — the linear v1 array is still the default authoring shape: **one `mode` field expresses the control flow**

::: warning Version scope
Both graph formats are accepted: **v1** (`schemaVersion: "1.0"`, a linear step array) and **v2** (`schemaVersion: "2.0"`, steps + edges + node kinds). `loop` and `invoke_skill` remain deferred; use `maxAttempts` / `reworkPolicy` for retry-style needs.
:::

---

## One-minute overview

```json
{
  "schemaVersion": "1.0",
  "inputs": [
    { "name": "customer", "type": "json" }
  ],
  "steps": [
    {
      "name": "enrich",
      "agentName": "data-analyst",
      "promptTemplate": "Enrich and return strict JSON: {{ inputs.customer | toJson }}",
      "mode": { "type": "sequential" },
      "outputVar": "enriched",
      "outputContentType": "json"
    },
    {
      "name": "vip-route",
      "agentName": "enterprise-sales",
      "promptTemplate": "VIP onboarding for {{ outputs.enriched.name }}",
      "mode": {
        "type": "conditional",
        "expression": "{{ outputs.enriched.tier == 'enterprise' }}"
      }
    },
    {
      "name": "notify-feishu",
      "agentName": "ops-bot",
      "promptTemplate": "Notify feishu: {{ outputs.enriched }}",
      "mode": { "type": "fan_out" }
    },
    {
      "name": "notify-email",
      "agentName": "ops-bot",
      "promptTemplate": "Notify email: {{ outputs.enriched }}",
      "mode": { "type": "fan_out" }
    },
    {
      "name": "wait-acks",
      "mode": { "type": "collect" }
    },
    {
      "name": "record",
      "promptTemplate": "Onboarded {{ inputs.customer.name }}",
      "mode": {
        "type": "write_memory",
        "employeeId": "{{ outputs.enriched.assignedEmployeeId }}",
        "file": "MEMORY.md",
        "mergeStrategy": "append"
      }
    }
  ]
}
```

How it reads:
1. `enrich` asks the data analyst to structure the customer info as JSON
2. If `tier == enterprise`, route to the enterprise-sales employee for VIP onboarding
3. In parallel (fan_out), notify Feishu and notify email
4. `collect` waits for both notifications
5. Append the result to the employee's `MEMORY.md`

---

## Core concepts

### v2 graphs: edges and node kinds

`schemaVersion: "2.0"` keeps the step shape and adds a graph layer:

| Field | Meaning |
|---|---|
| `edges[]` | `{ from, to, type }` with `success` / `failure` / `conditional` |
| `nodeKind` | `AGENT` / `TEAM` / `SCRIPT` / `APPROVAL` / `SOP` / `REMOTE` |
| `maxAttempts` / `maxReworks` / `reworkPolicy` | Retry and rework limits per node |
| `artifactContract` | What the node must produce, checked by the runtime |

The canvas lists **顺序 / 扇出 / 汇聚 / 条件 / 等待审批 / 分发渠道 / 写入记忆** node types when adding a node, and can switch between layout and JSON editing.

### Seven step modes (v1)

| Mode | Behavior | Required fields | Key semantics |
|---|---|---|---|
| `sequential` | Run after the previous step; previous output → `{{input}}` | — | Default mode |
| `fan_out` | Runs in parallel with consecutive `fan_out` steps; all receive the same `{{input}}` | — | Boundary detected at compile time: from this step onward, the first non-`fan_out` / non-`collect` step terminates the group |
| `collect` | Joins the most recent `fan_out` group's outputs with `\n\n---\n\n` into `{{input}}` | — | At least 2 consecutive `fan_out` steps must precede; compile-time check |
| `conditional` | Runs only if the Pebble expression is true | `expression` | When false, skipped; `{{input}}` is preserved (carries over previous step's) |
| `await_approval` | Pauses the run; sends an approval | `approvalKind`, `approverChannels[]` | Resumes to next step on approval; timeout follows workspace policy |
| `dispatch_channel` | Multi-channel delivery of `{{input}}` | `channels[]` | Per-channel failure follows `errorMode` |
| `write_memory` | Writes employee memory file | `employeeId`, `file`, `mergeStrategy` | Four strategies: `append` / `replace_section` / `upsert_kv` / `overwrite` |

> **Not yet available**: `loop` (iterate N times or per-item over an array) and `invoke_skill` (call a skill without going through an employee). v2 graphs cover retry/rework through `maxAttempts` / `reworkPolicy`.

> **`await_approval` channel notifications (actually delivered since 1.7.0)**: each element of `approverChannels[]` is either
> - `"channelType"` (e.g. `"web"`) — **not actively pushed**; resolve from the admin side; or
> - `"channelType:targetId"` (e.g. `"feishu:oc_xxx"`, `"wecom:xxx"`) — **pushes an approval notification** to that target (Feishu/WeCom group).
>
> Once approved, the workflow **resumes from the paused step automatically** (the resolve → resume bridge). In a Feishu/WeCom group you can **tap the card's Approve/Deny button** to resolve it directly. See [Approval & security](./security).

### Expressions: a Pebble subset

Workflow does **not** use a full template engine — it supports the same Pebble subset as Kestra, just enough to gate conditionals and reference variables, with no code execution.

| Category | Syntax |
|---|---|
| Variable references | `inputs.X` / `outputs.varname.field` / `vars.X` / `now` / `flow.id` |
| Operators | `==` `!=` `<` `<=` `>` `>=` `and` `or` `not` `+` `-` |
| Built-in filters | `length` / `lower` / `upper` / `default('x')` / `toJson` / `fromJson` / `date(format)` |
| JSONPath | `\| jq('.field.subfield')` |
| String tests | `\| contains('x')` / `\| startsWith('x')` / `\| matches('regex')` |

**Not supported** (rejected at compile time):
- User-defined functions / macros
- `include` / `extends`
- File I/O / network I/O
- Any side-effecting operations

### Output type: text vs json

Each step's `outputContentType` decides how downstream steps can access it:

| outputContentType | Default | Pebble access rules |
|---|---|---|
| `text` | ✅ | `outputs.X` is a string; `outputs.X.field` **fails at compile time**; `\| jq(...)` **fails at runtime** |
| `json` | — | Runtime `JSON.parse`; failure follows `errorMode`; field access / `jq(...)` are valid |

**Agent steps default to `outputContentType=text`** — LLM natural-language output isn't structured JSON. To do conditionals or field access, you must:
1. **Explicitly** request strict JSON in the `promptTemplate` ("return strict JSON: {...}")
2. Set that step's `outputContentType` to `json`

### Compile-time illegal combinations (publish rejects)

| Combination | Reason |
|---|---|
| Multiple consecutive `fan_out` with no `collect` to terminate | `{{input}}` for the next step is ambiguous |
| `collect` without preceding `fan_out` | Nothing to collect |
| `await_approval` mixed inside a `fan_out` group | Multiple concurrent approvals fired with no aggregation UX |
| `agentName` references a non-existent / disabled / cross-workspace employee | ACL fail |
| Pebble expression references an undeclared variable | Compile-time |
| `outputs.X.field` but step X is `text` | Compile-time type error |
| `dispatch_channel` references a channel not in the workspace allowlist | ACL |
| `write_memory` references an employeeId outside the workspace | ACL |
| Step count > 200 (default cap) | Runaway-config guard |

Publish runs `WorkflowCompiler.validate(graphJson) → List<CompileError>`. Each error points at a step name + field path; the Monaco editor highlights them inline.

---

## Using workflow from the UI

### Entry point

`Settings → Workflows` (route `/settings/workflows`) → list → **+ New**.

::: tip
The Workflows list is empty on a fresh install. There are no built-in business templates — author your own, or ask the draft generator for a first pass.
:::

### Editor: canvas + JSON

- **Canvas**: add nodes (顺序 / 扇出 / 汇聚 / 条件 / 等待审批 / 分发渠道 / 写入记忆), toggle layout, switch to JSON editing for full control
- **JSON**: schema validation, autocomplete, static Pebble checking
- **Template dropdown**: built-in skeletons fetched from `GET /api/v1/workflows/draft/templates`
- **Pre-compile**: `POST /api/v1/workflows/{id}/compile` returns compile diagnostics — **does not write a revision, does not actually run**
- **Publish**: compile → ACL validate → write a new `aiworker_workflow_revision` row (integer revision +1)
- **Run now**: enabled once a revision is published; starts a real run and opens the workbench

### Natural language → workflow draft (v1.3.0)

`POST /api/v1/workflows/draft/generate` takes a free-form description ("I want a customer ticket triage flow with a Feishu entry, routing by tier — enterprise / pro / standard — to different handlers"), runs an internal agent to emit the corresponding `graph_json`, and **immediately compiles + returns** with diagnostics attached.

Use cases:
- Authors who don't know the JSON DSL get a publishable first draft to refine in Monaco
- Bulk-feeding old SOP docs through the generator to get candidate workflow templates
- During customer co-creation, turn "how I want this to work" into something visualizable fast

Response shape:
```json
{
  "graphJson": "...",          // can be PUT directly into a draft
  "compileErrors": [...],      // same diagnostics as /compile
  "modelUsed": "qwen-plus",
  "tokenUsage": { ... }
}
```

::: tip Doesn't replace Monaco editing
The generator **never publishes directly** — it only emits a draft (via `saveDraft`); a human still has to review → compile → publish. The generated JSON may carry compile errors; the author cleans them up before publishing.
:::

### Run workbench

Every run persists as `aiworker_workflow_run` + `aiworker_workflow_run_step`, and is replayable at `/runs/{runId}`:

- **Snapshot graph** — the graph as it ran
- **Timeline / event stream** — per-step start, end, duration, token usage
- **Checkpoints** — resumable state
- **Workspace files** — what the run produced
- **SCM diff** — code changes, with repository context
- **Sandbox terminal** (admin) — inspect the execution sandbox

### Trigger sources

A run starts from one of three paths: **Run now** (manual, `POST /{id}/runs`), a [Trigger](./triggers.md), or `await_approval` resume.

::: tip 1.4.0: triggers now live in the Scheduler
As of v1.4.0, **Scheduled Jobs** and **Triggers** are merged into a single **Scheduler** page (`Settings → Scheduler`, route `/settings/scheduler`) with three tabs: **Scheduled Jobs / Event Triggers / Run History**. To attach a trigger to a workflow, create a `target_type=workflow` rule on the Scheduler's **Event Triggers** tab. See [Triggers](./triggers.md).
:::

---

## API reference

All endpoints live under `/api/v1/workflows/`. Requests must carry the `X-Workspace-Id` header.

### CRUD

| Method | Path | Description |
|---|---|---|
| `GET` | `/api/v1/workflows` | List all workflows in the current workspace |
| `POST` | `/api/v1/workflows` | Create a new workflow (draft starts empty) |
| `GET` | `/api/v1/workflows/{id}` | Fetch workflow metadata + inline draft |
| `PUT` | `/api/v1/workflows/{id}` | Update workflow metadata (name / description / enabled) |
| `PUT` | `/api/v1/workflows/{id}/draft` | Save the inline draft graph_json (does not compile) |
| `DELETE` | `/api/v1/workflows/{id}` | Soft-delete |

### Compile / Publish / Run

| Method | Path | Description |
|---|---|---|
| `POST` | `/api/v1/workflows/{id}/compile` | Compile the current draft and return diagnostics — **does not persist a revision** |
| `POST` | `/api/v1/workflows/{id}/publish` | Compile + persist a new revision; updates `latest_revision_id` |
| `POST` | `/api/v1/workflows/{id}/runs?userId=` | **Run now** — execute the published revision; `triggeredBy` becomes `manual:<userId>` |

### Draft generator (built-in in v1.3.0)

| Method | Path | Description |
|---|---|---|
| `GET` | `/api/v1/workflows/draft/templates` | List built-in draft templates |
| `POST` | `/api/v1/workflows/draft/preview-compile` | Compile arbitrary graph_json — surfaces real diagnostics before a workflow row exists |
| `POST` | `/api/v1/workflows/draft/generate` | **Natural language → workflow draft** — describe the flow, an agent emits graph_json + compile diagnostics |

### Run inspection / resume

| Method | Path | Description |
|---|---|---|
| `GET` | `/api/v1/workflows/{id}/runs?limit=...` | Recent runs of a workflow (default 50) |
| `GET` | `/api/v1/workflows/runs/paused?limit=...` | All paused runs across the workspace (operator entry point) |
| `GET` | `/api/v1/workflows/runs/{runId}` | One run's detail + all step rows (input / output / duration) |
| `POST` | `/api/v1/workflows/runs/{runId}/resume` | Resume from `await_approval` pause (called automatically when an approval lands; not for manual use) |

::: tip Three ways to start a run
1. **Run now** — the workflow must be **enabled and published**; `POST /api/v1/workflows/{id}/runs?userId=<id>` with `{"inputs":{...}}` records `triggeredBy = manual:<userId>`
2. **Via a trigger** — configure a trigger in [Triggers](./triggers.md) pointing at this workflow (`target_type=workflow`)
3. **Via `await_approval` resume** — the resume endpoint pushes a paused run forward

For a dry run without execution, use `/draft/preview-compile` (compile only — no persist, no run).
:::

---

## Security model

### Three-layer ACL

| Role | Capabilities |
|---|---|
| `workflow:author` | Edit drafts, read own runs |
| `workflow:publisher` | Publish revisions; static ACL checks fire here |
| `workflow:operator` | Start/stop triggers, cancel runs, view other people's runs |

### Per-step execution identity

Every step carries in its ExecutionContext:
- `workspaceId`: must equal the workflow's workspace
- `actingAgentId`: for `sequential` and the three aiworker modes → that step's agent; for other modes → publisher as fallback
- `triggeredBy` / `workflowId` / `revisionId` / `runId`: for audit traceability

### Cross-workspace isolation

At publish time `WorkflowAclValidator.checkAll(graphJson)` runs:
- `agentName` references must point to an employee in the current workspace
- `dispatch_channel` channels must be in the workspace allowlist
- `write_memory` employeeIds must be inside the current workspace

Any failure → publish fails, transaction rolls back, **no revision row written, no `latest_revision_id` update**.

### Relationship with [MCP per-agent tool binding](./mcp.md)

Workflow **cannot** grant employees additional tools. When an agent step calls a tool, it goes through the same `AgentBindingService.getEffectiveToolNames(agentId)` ACL — what an employee can do inside a workflow is exactly what it can do in normal chat.

---

## Internal storage URI for payloads

Workflow inputs / outputs / intermediate artifacts above the 4KB default threshold are auto-spilled to the `aiworker_workflow_payload` table (v1.3.0: same-DB storage) or local filesystem fallback, and replaced inline with a `payload://` URI. This avoids large contexts blowing out the message column — see commit `9c81dba0 feat(workflow): payload fs fallback for medium-size payloads`.

```text
payload://run/abc123/step/enrich/output → resolved by the backend at access time
```

The UI lazy-loads on demand.

---

## Data model

The workflow subsystem touches 8 tables:

| Table | Purpose |
|---|---|
| `aiworker_workflow` | Workflow root (id / name / workspace) |
| `aiworker_workflow_revision` | Published revisions (integer revision; full graph_json snapshot; immutable) |
| `aiworker_workflow_run` | One execution (runId / triggerSource / status / startedAt / endedAt) |
| `aiworker_workflow_run_step` | Per-step input/output/duration inside a run |
| `aiworker_workflow_run_pause` | Persistent `await_approval` pause state (survives restart) |
| `aiworker_workflow_payload` | Large-payload internal storage (target for `payload://` URI) |
| `aiworker_trigger` | Trigger configurations (with cron `pattern_version`) |
| `aiworker_trigger_event` | Event dedup + rate-limit history |

---

## Known limitations

- **No `loop` step** — can't iterate per-item. Workaround: a fixed number of `fan_out` branches, or v2 `maxAttempts` / `reworkPolicy` for retries
- **No `invoke_skill` step** — skills must be attached to an agent and invoked through the agent
- **No cross-workspace sharing** — to reuse a workflow template across workspaces, copy it
- **No realtime collaborative editing** — concurrent edits to the same draft: **last write wins**
- **Retry is node-wide** — finer-grained per-branch retry is not exposed in the UI

---

## Related

- [AI-Coding Delivery Loop](./loopforge.md) — requirement → publish → run → delivery → merge
- [Triggers](./triggers.md) — workflow's event entry point
- [Approval & security](./security.md) — what `await_approval` plugs into
- [Agents](./agents.md) — what `agentName` references
- [Channels](./channels.md) — what `dispatch_channel` can reach
- [Memory](./memory.md) — which file `write_memory` writes to
