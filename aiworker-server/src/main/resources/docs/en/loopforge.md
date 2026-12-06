---
title: AI-Coding Delivery Loop (LoopForge-aligned) — Requirement to Merge
description: The delivery loop shipped in AIWorker — code project profiles, DAG workflows, run workbench, multi-repo requirement delivery, quality gates, cost reporting and remote runners.
head:
  - - meta
    - name: keywords
      content: AIWorker,delivery loop,LoopForge,code project,workflow,requirement delivery,merge request,quality gate,run workbench,runner
---

# AI-Coding Delivery Loop (LoopForge-aligned)

This page walks the delivery loop that is already shipped in AIWorker: **create a business domain → configure a code project → author and publish a workflow → run it → create a requirement → open a delivery → merge the MR → sync to completed**.

> "LoopForge" here refers to an engineering-loop capability baseline (code project profiles, publishable workflows, observable runs, requirement and multi-repo delivery, quality gates, cost and remote runners). AIWorker keeps its existing channels, auth/RBAC, ACP, skills, memory, approvals/audit and desktop bridge.

---

## Capability map

| Capability | Where | Status |
|------------|-------|--------|
| Code project profile (repo / toolchain / PR platform) | `Settings → Code Projects` | UI |
| Workflow authoring (canvas + JSON, compile, publish, run now) | `Settings → Workflows` | UI |
| Run workbench (graph snapshot, timeline, events, checkpoints, files, SCM, sandbox terminal) | `/runs/{runId}` | UI |
| Requirements and multi-repo delivery (issue import, open MR, sync merge) | `Requirements` | UI |
| Quality gates (command / manual / MR; after executable / before publish) | Per-agent REST API | API |
| Run cost, evaluation and suggestions | REST API | API |
| Runner registration, task queue, remote nodes | REST API | API |
| Business domain + dedicated workspace | REST API (provision) | API |

> Workflows, code projects and requirements are **workspace-scoped**. Switch the workspace before each step below.

---

## Prerequisites

1. **A working model** — enable at least one provider under `Settings → Models` (see [Quickstart](./quickstart)).
2. **Agents** — workflow steps bind by `agentId`. Create them on the `Agents` page, or let domain provisioning create the default roster.
3. **PR token** — deliveries create merge requests on GitHub / GitLab / Gitea. Tokens are read from environment variables only; never commit them:

   ```bash
   # highest priority first
   export AIWORKER_PR_TOKEN_PROJECT_<projectId>=<token>
   export AIWORKER_PR_TOKEN_WS_<workspaceId>=<token>
   export AIWORKER_PR_TOKEN=<token>
   ```

4. **Correct working directory** — the H2 path is resolved against the JVM working directory. Start from the repo root with `scripts/start.bat` to avoid a second database under `aiworker-server/data`.

---

## End-to-end example

The flow below was verified end to end (credentials redacted). Replace hosts, repos and agent IDs with your own.

### Step 1 — Create a business domain (and its workspace)

Provisioning is REST-only. It creates a workspace, two knowledge bases, the roster agents, and — when `gitRepoUrl` is given — a default code project.

```bash
curl -X POST "http://localhost:18088/api/v1/business-domains/provision" \
  -H "Authorization: Bearer $AIWORKER_TOKEN" \
  -H "Content-Type: application/json" \
  -d '{
    "name": "SRM",
    "slug": "srm",
    "description": "Supplier management",
    "gitRepoUrl": "https://gitlab.example.com/group/srm.git",
    "baseBranch": "main",
    "concurrency": 2,
    "unitPricePerM": 0
  }'
```

Keep the returned `id` (domain) and `workspaceId`. Every later call needs `X-Workspace-Id: <workspaceId>`.

> Omit `agents` to use the `aiworker.business-domain.agents` default roster; pass an array to create only the roles you list.

### Step 2 — Configure the code project

Open `Settings → Code Projects` in that workspace. Key fields:

| Field | Meaning | Example |
|-------|---------|---------|
| `name` / `slug` | Display name / unique key | `SRM main` / `srm-main` |
| `repoUrl` / `vcs` / `defaultBranch` | Clone URL, VCS, default branch | `https://gitlab.example.com/group/srm.git` / `git` / `main` |
| `provider` | PR platform | `gitlab` / `github` / `gitea` |
| `providerApiBase` | **Platform root**, not the full API URL | `https://gitlab.example.com` |
| `providerProjectRef` | GitLab: numeric id or `group/repo`; GitHub/Gitea: `owner/repo` | `group/srm` |
| `buildSystem` / `buildCommand` / `testCommand` | Sandbox build/test commands | `maven` / `mvn -q -DskipTests package` / `mvn test` |
| `timeoutSecs` | Per-command timeout | `1800` |

> For GitLab the provider appends `/api/v4/projects/<urlencoded ref>/merge_requests`; setting `providerApiBase` to `.../api/v4` duplicates the path.

### Step 3 — Author a workflow

`Settings → Workflows → + New workflow`. Use the canvas or `JSON edit`:

```json
{
  "schemaVersion": "1.0",
  "inputs": [{ "name": "requirement", "type": "text" }],
  "steps": [
    {
      "name": "requirement_analysis",
      "agentName": "Requirement Analyst",
      "agentId": "<requirement-analyst-agent-id>",
      "mode": { "type": "sequential" },
      "timeoutSecs": 900,
      "promptTemplate": "Turn this requirement into a structured spec:\n\n{{ inputs.requirement }}",
      "outputVar": "requirement_spec",
      "outputContentType": "text"
    },
    {
      "name": "solution_design",
      "agentName": "Solution Designer",
      "agentId": "<solution-designer-agent-id>",
      "mode": { "type": "sequential" },
      "timeoutSecs": 900,
      "promptTemplate": "Produce a technical design from the spec:\n\n{{ outputs.requirement_spec }}",
      "outputVar": "design_doc",
      "outputContentType": "text"
    },
    {
      "name": "implementation",
      "agentName": "AI Coder",
      "agentId": "<ai-coder-agent-id>",
      "mode": { "type": "sequential" },
      "timeoutSecs": 900,
      "promptTemplate": "Produce the code deliverables from spec and design:\n\n{{ outputs.requirement_spec }}\n\n{{ outputs.design_doc }}",
      "outputVar": "implementation",
      "outputContentType": "text"
    },
    {
      "name": "code_review",
      "agentName": "Code Reviewer",
      "agentId": "<code-reviewer-agent-id>",
      "mode": { "type": "sequential" },
      "timeoutSecs": 900,
      "promptTemplate": "Review the implementation and list blockers:\n\n{{ outputs.implementation }}",
      "outputVar": "review_report",
      "outputContentType": "text"
    }
  ]
}
```

Three hard rules:

1. **`agentId` must be a string** — Snowflake IDs exceed JS safe integers.
2. **`step.name` and `outputVar` use snake_case** — they end up in Pebble expressions, where hyphens parse as minus.
3. **Reference upstream output as `{{ outputs.<outputVar> }}`**, never by step name; `text` outputs cannot be indexed — use `json` and ask the model for strict JSON if you need fields.

### Step 4 — Compile, publish, run now

1. `Compile` — diagnostics only, no revision is written.
2. `Publish` — writes an immutable revision and advances `latest_revision_id`.
3. `Run now` — enters the `requirement` input and executes for real.

Equivalent API calls:

```bash
curl -X POST "http://localhost:18088/api/v1/workflows/<workflowId>/compile" \
  -H "Authorization: Bearer $AIWORKER_TOKEN" -H "X-Workspace-Id: <workspaceId>"

curl -X POST "http://localhost:18088/api/v1/workflows/<workflowId>/publish" \
  -H "Authorization: Bearer $AIWORKER_TOKEN" -H "X-Workspace-Id: <workspaceId>" \
  -H "Content-Type: application/json" -d '{"note":"initial publish"}'

curl -X POST "http://localhost:18088/api/v1/workflows/<workflowId>/runs?userId=1" \
  -H "Authorization: Bearer $AIWORKER_TOKEN" -H "X-Workspace-Id: <workspaceId>" \
  -H "Content-Type: application/json" \
  -d '{"inputs":{"requirement":"Add a supplier-grouped export to purchase orders"}}'
```

> `Run now` requires a published revision; the button stays disabled until then.

### Step 5 — Inspect the run workbench

Open `/runs/{runId}` from the `Runs (n)` list. Read-only views: graph snapshot, timeline/events, checkpoints, workspace files, SCM diff, and (admin) sandbox terminal.

### Step 6 — Create a requirement bound to project and workflow

`Requirements → New requirement`. Pick the **code project** and **workflow** from the optional selects.

> The project list only contains projects whose business domain belongs to the **current workspace**. An empty list in the default workspace is isolation, not a bug.

Issues can also be imported with `Import Issue` (GitHub/GitLab, idempotent).

### Step 7 — Open a delivery (creates the MR)

Requirement detail → `Add delivery`:

| Field | Meaning |
|-------|---------|
| Project ID | Code project in this workspace |
| Source branch | Branch containing the changes, e.g. `feature/srm-export` |
| Target branch | Merge target, e.g. `main` or a throwaway verification branch |
| Title / description | MR title and body |
| Workflow run ID (optional) | Link the producing run for traceability |

The backend creates the MR via the configured provider and persists a delivery row.

> Rehearse against a throwaway target branch (e.g. `aiworker-e2e-target-<date>`) before touching `main`.

### Step 8 — Merge, then sync

Click `Sync` in the requirement detail. The backend polls each delivery's MR status and returns `{total, merged, failed, requirementStatus}`. Once everything is merged, the requirement moves from `delivering` to `completed`.

### Step 9 (optional) — Add quality gates to an agent

Gates are defined per agent and evaluated automatically at the workflow stage:

```bash
curl -X POST "http://localhost:18088/api/v1/agents/<agentId>/quality-gates" \
  -H "Authorization: Bearer $AIWORKER_TOKEN" -H "X-Workspace-Id: <workspaceId>" \
  -H "Content-Type: application/json" \
  -d '{
    "name": "unit-tests",
    "mode": "command",
    "stage": "after_execution",
    "onFailure": "reject",
    "executionScope": "run",
    "command": "mvn -q test",
    "timeoutSecs": 600,
    "enabled": true,
    "sortOrder": 10
  }'
```

`mode`: `command` / `manual` / `mr`. `stage`: `after_execution` / `before_publish`. `onFailure`: `loop` / `reject` / `fail` / `human`. `executionScope`: `run` / `repositories`. Command gates run in the sandbox and fail closed when the sandbox is unavailable.

### Step 10 (optional) — Cost and remote execution

Run cost, evaluation and suggestions are exposed via REST (cost / evaluation endpoints). Runners register over the protocol API, lease tasks and report results; DAG remote nodes dispatch and cancel their work.

---

## Pitfalls

| Symptom | Cause | Fix |
|---------|-------|-----|
| Empty project select | No domain/project in the current workspace | Switch workspace or provision first |
| `acl.agent_not_resolvable` | `agentId` lost precision or agent is in another workspace | Send `agentId` as a string; check workspace |
| `graph.parse_failed` | `mode` / `errorMode` written as a string | `mode` must be an object, e.g. `{"type":"sequential"}` |
| `Run now` disabled after save | No published revision | Publish first |
| Delivery 401/403 | PR token missing or insufficient scope | Set `AIWORKER_PR_TOKEN*`; use a project/group token |
| MR 404 | `providerProjectRef` or `providerApiBase` wrong | Use numeric id or `group/repo`; apiBase is the root URL |
| Sync stays `delivering` | MR not merged yet | Merge, then sync again |

---

## API quick reference

| Capability | Method | Path |
|------------|--------|------|
| Provision domain + workspace | `POST` | `/api/v1/business-domains/provision` |
| List code projects | `GET` | `/api/v1/code-projects?businessDomainId=` |
| Create / update code project | `POST` / `PUT` | `/api/v1/code-projects` / `/api/v1/code-projects/{id}` |
| Workflow CRUD | `GET/POST/PUT/DELETE` | `/api/v1/workflows` |
| Draft / compile / publish | `PUT` / `POST` / `POST` | `/api/v1/workflows/{id}/draft` · `/compile` · `/publish` |
| Run now | `POST` | `/api/v1/workflows/{id}/runs?userId=` |
| Run workbench data | `GET` | `/api/v1/workflows/runs/{runId}` |
| Requirements | `GET/POST` | `/api/v1/requirements` |
| Open delivery / sync | `POST` / `POST` | `/api/v1/requirements/{id}/deliveries` · `/deliveries/sync` |
| Agent quality gates | `GET/POST/PUT/DELETE` | `/api/v1/agents/{agentId}/quality-gates` |

Every call needs `Authorization` and `X-Workspace-Id` (cross-workspace access is treated as not-found).

---

## Related

- [Workflow](./workflow) — DSL, Pebble expressions, compile rules
- [Triggers](./triggers) — schedule or event driven workflows
- [Agents](./agents) — the executors behind workflow steps
- [Security and approvals](./security) — approvals, credentials, audit
- [Console UI](./console) — page-to-API map
