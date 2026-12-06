---
title: SOP + OKF Guide
description: From policy documents to executable SOPs — knowledge bases, OKF import/export, cross-KB links, AI generation/rewrite, versions, agent branches and the bottom tray.
---

# SOP + OKF Guide

> Applies to AIWorker 2.1.0-SNAPSHOT (2026-11).

## 1. Core concepts

| Concept | What it is | Where |
|---|---|---|
| **OKF** | A concept-page bundle with links and citations; importable/exportable as zip | Wiki → **OKF Bundle** tab |
| **SOP** | A conversational state machine: nodes + edges + slots + per-node tool allowlist | Sidebar → **SOPs** |

```text
policy document → OKF concepts → SOP draft → validate → publish
→ router matches intent → node execution / human handoff
→ feedback → versions → agent branches
```

## 2. Knowledge base and uploads

1. Open **Wiki** and create a knowledge base.
2. Open it → **Sources** tab → upload PDF/DOCX/Markdown/TXT or paste text.
3. The ingestion pipeline parses, chunks, creates Wiki pages and links/citations.
4. These concept pages are what SOP nodes reference through `knowledgeScope`.

## 3. OKF import / export

- **Export**: Wiki → **OKF Bundle** → Export zip. The bundle contains `index.md`, `log.md` and concept pages under `sources/`, `topics/`, `playbooks/`, `rules/`, `query-analysis/`.
- **Import**: prepare a zip/md bundle and click **Import zip/md**. Pages are written directly (no LLM rewrite) and marked as human-maintained.
- Supported concept types: `Source Document`, `Source Section`, `Topic`, `Playbook`, `Business Rule`, `Query Analysis`.

```markdown
---
type: Playbook
title: Order cancellation
description: Standard flow for cancelling a created order
aliases: [cancel order, refund]
---
# Summary
...
# Content
...
# Citations
[1] [Policy](aiworker://wiki/raw/1)
```

## 4. Cross-knowledge-base links

Write in a Wiki page body:

```markdown
[[targetKbId/slug]]
[[targetKbId/slug|display text]]
```

Example:

```markdown
See [[2123392977465896962/refund-authority|Refund approval limits]].
```

How to get the target KB id:

1. The `kbId` query parameter in the target Wiki URL;
2. `GET /api/v1/wiki/knowledge-bases` → `data[].id`;
3. The agent KB binding list.

Rules:

| Rule | Detail |
|---|---|
| Cross-KB targets must be **kbId/slug** | Title matching only works inside the same KB |
| Display text is optional | Defaults to the slug |
| No existence pre-check | A stale slug shows "page not found" in the target KB |
| Exempt from local broken-link lint | Cross-KB refs are skipped by the source KB's lint |
| No reverse link in the target KB | The outgoing ref is stored on the source page only |
| OKF export converts to absolute links | `aiworker://wiki/knowledge-bases/<kbId>/pages/<slug>` |
| Permission required | The current account must be able to open the target KB |

## 5. Create a SOP

### A. AI generate

1. Open **SOPs** → **AI Generate**.
2. Enter a name (optional), a business description (required) and optional source text.
3. Review the generated graph and validation result, then **Save**.
4. **Publish** to make it routable.

If the model is unavailable, a valid three-node draft is returned with a warning.

### B. Duplicate

Select a published SOP → **Duplicate** → edit a few nodes → publish.

### C. Restore a version

Select a SOP → **Versions** → **Rollback**. The restored SOP becomes a draft and must be published again.

### D. Edit JSON

**New SOP** → edit the graph JSON → Validate → Save → Publish.

## 6. SOP JSON

```json
{
  "schemaVersion": "1",
  "startNodeId": "collect",
  "terminalNodeIds": ["done"],
  "nodes": [
    {
      "nodeId": "collect",
      "type": "collect_info",
      "name": "Collect info",
      "instruction": "Collect the order id and refund reason",
      "expectedInfo": ["order_id", "reason"],
      "allowedActions": ["ask_user", "advance"],
      "allowedTools": [],
      "knowledgeScope": {
        "kbId": "2123392977465896962",
        "concepts": ["topics/complaint", "rules/refund-authority"]
      }
    },
    {
      "nodeId": "done",
      "type": "terminal",
      "name": "Done",
      "instruction": "Report the result to the user",
      "allowedActions": ["reply"],
      "allowedTools": []
    }
  ],
  "edges": [{ "from": "collect", "to": "done", "condition": "Information complete" }]
}
```

Node types: `collect_info`, `action`, `handoff`, `subflow`, `terminal`.

Node fields:

| Field | Meaning |
|---|---|
| `nodeId` | Unique node id |
| `name` | Display name |
| `instruction` | Self-contained instruction; the LLM only sees the current node and direct successors |
| `expectedInfo` | Slots collected by this node |
| `allowedActions` | `ask_user` / `reply` / `advance` / `handoff_human` / `call_tool:<tool>` |
| `allowedTools` | Per-node tool allowlist |
| `knowledgeScope` | `{ "kbId": "...", "concepts": ["..."] }` |
| `subSopId` | Child SOP id for `subflow` |
| `condition` | Branch hint |

Validation: unique node ids, valid start/terminals, valid edges, full reachability and guaranteed termination; `subflow` requires `subSopId`.

## 7. AI rewrite

1. Select a SOP → **AI Rewrite**.
2. Enter one instruction, e.g. "make step 3 hand off to a human" or "add a finance node above 5000".
3. Review the result and save.
4. If the model is unavailable, the current graph is left unchanged with a warning.

## 8. Versions and agent branches

- Creating, updating and publishing write a revision snapshot.
- Editing a published SOP bumps the patch version and returns it to `draft`.
- **Versions** lists snapshots; rollback restores content as `draft`.
- **Agent branches**: select employee → create/open a branch → edit → **Sync from master** / **Promote to master** / branch version rollback.
- Runtime routing resolves the branch for the conversation's agent; the conversation state shows `(agent branch)`.

## 9. Bottom tool tray

The bottom of the SOP page has a persistent tool dock with **Agent branches** and **Versions**:

- Clicking a tab expands the tray above the dock.
- The tray body scrolls **both horizontally and vertically**; the table has a minimum width so no column is clipped.
- Drag the tray's top edge to resize it; **Collapse** returns the height to the editor.
- The table headers stay visible while scrolling.

## 10. Testing

```bash
# Validate a SOP
curl -X POST http://localhost:18088/api/v1/sops/123456/validate \
  -H "Authorization: Bearer <token>" -H "X-Workspace-Id: 1"

# Conversation SOP state
curl http://localhost:18088/api/v1/sops/conversations/<conversationId>/state \
  -H "Authorization: Bearer <token>" -H "X-Workspace-Id: 1"
```

Expected:

```text
SOP: Complex after-sales complaint | Version: 1.0.1 (agent branch) | State: active | Node: Intake
```

## 11. FAQ

| Symptom | Fix |
|---|---|
| AI generate returns a basic 3-node draft | Model unavailable; configure one in Settings → Models |
| AI rewrite made no change | Model timed out; the original graph is preserved |
| Router never matches | Check `published`, `triggerIntents` and `agentId` |
| Branch not used | Branch must be `active` and the conversation agent must match |
| Cross-KB link 404 | Target slug does not exist or the account cannot access the target KB |
| No backlink in target KB | Cross-KB refs are source-only by design |
| Conversation stuck on a node | Call `sop_status`; use `sop_handoff` or cancel the conversation SOP |