# Frontend and Backend Behavior-Preserving Optimization Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Improve frontend accessibility and task-monitor visual correctness, and remove verified backend parsing, query, and thread-pool waste without changing business behavior or API contracts.

**Architecture:** Apply small, independently testable edits. Frontend changes add semantic names/states, keyboard focus feedback, and fix the timeline status selector. Backend changes reuse parsed message parts, return creation state from the existing get-or-create query, replace stream-status read/modify/write with a targeted update, and use Java 21 virtual threads for the legacy agent SSE subscription.

**Tech Stack:** Vue 3.5, TypeScript, Element Plus, Vitest, happy-dom, Java 21, Spring Boot, MyBatis-Plus, JUnit 5, Mockito.

**Spec:** This plan implements the approved direct-execution request in the current conversation: preserve current behavior while optimizing frontend code/visual details and backend efficiency.

## Global Constraints

- Do not change API request/response shapes, HTTP status behavior, SSE event names, event ordering, or persistence schemas.
- Do not change conversation ownership/workspace checks, webchat title/session overwrite rules, message rendering semantics, or external path stripping.
- Do not alter streaming state ownership, route prefetching, large-component structure, queueing, or concurrency limits.
- Do not add database migrations, caches, new dependencies, or configuration switches.
- Preserve all existing uncommitted MCP and task-monitor work.
- Backend verification must run with JDK 21 at `D:\Software Install Package\Java\jdk-21`.
- Do not commit unless the user explicitly requests it.

---

### Task 1: Add a non-mutating frontend lint command

**Files:**
- Modify: `aiworker-ui/package.json`

**Interfaces:**
- Consumes: Existing ESLint configuration and local `eslint` binary.
- Produces: `pnpm lint:check` (or equivalent local binary invocation) that reports problems without modifying source files.

- [x] **Step 1: Add the script without changing the existing auto-fix command**

```json
{
  "scripts": {
    "lint": "eslint src --fix && node scripts/check-snowflake-precision.mjs",
    "lint:check": "eslint src && node scripts/check-snowflake-precision.mjs"
  }
}
```

- [x] **Step 2: Run the new command**

Run from `aiworker-ui`: `./node_modules/.bin/eslint src && node scripts/check-snowflake-precision.mjs`

Expected: exit code 0; existing warnings may remain, but no new errors.

### Task 2: Improve chat controls and task-monitor accessibility

**Files:**
- Modify: `aiworker-ui/src/views/ChatConsole.vue`
- Modify: `aiworker-ui/src/components/chat/RunOverviewPanel.vue`
- Test: `aiworker-ui/src/components/chat/__tests__/RunOverviewPanel.test.ts`

**Interfaces:**
- Consumes: Existing i18n keys `chat.conversations`, `common.more`, `chat.runOverview.expand`, and `chat.runOverview.collapse`.
- Produces: Buttons with explicit accessible names; overflow menu exposes expanded/haspopup state; all three controls expose keyboard focus using `--mc-primary`.

- [x] **Step 1: Extend the existing RunOverviewPanel regression test**

Add assertions after the initial mount:

```ts
const collapse = document.querySelector('.run-overview__collapse') as HTMLButtonElement
expect(collapse.type).toBe('button')
expect(collapse.getAttribute('aria-label')).toBe('chat.runOverview.collapse')
```

After clicking the rail:

```ts
expect((document.querySelector('.run-overview__rail') as HTMLButtonElement).getAttribute('aria-label'))
  .toBe('chat.runOverview.expand')
```

- [x] **Step 2: Run the focused test and confirm the new assertions fail**

Run: `./node_modules/.bin/vitest run src/components/chat/__tests__/RunOverviewPanel.test.ts`

Expected: FAIL because the buttons do not yet expose `type="button"` / `aria-label`.

- [x] **Step 3: Add semantic button attributes**

In `ChatConsole.vue`:

```vue
<button
  v-if="isMobile"
  type="button"
  class="conv-toggle-btn"
  :aria-label="$t('chat.conversations')"
  :title="$t('chat.conversations')"
  @click="convPanelOpen = !convPanelOpen"
>
```

```vue
<button
  ref="headerBtnRef"
  type="button"
  class="header-btn"
  :aria-label="$t('common.more')"
  :aria-expanded="headerMenuOpen"
  aria-haspopup="menu"
  :title="$t('common.more')"
  @click="headerMenuOpen = !headerMenuOpen"
>
```

In `RunOverviewPanel.vue`, add `type="button"` and `:aria-label` to both `.run-overview__rail` and `.run-overview__collapse`, matching their existing title keys.

- [x] **Step 4: Add behavior-neutral focus styles**

Add component-scoped rules next to each control's existing styles:

```css
.header-btn:focus-visible,
.conv-toggle-btn:focus-visible {
  outline: 2px solid var(--mc-primary);
  outline-offset: 2px;
}
```

```css
.run-overview__rail:focus-visible,
.run-overview__collapse:focus-visible {
  outline: 2px solid var(--mc-primary);
  outline-offset: 2px;
}
```

- [x] **Step 5: Run focused tests and type checking**

Run:

```bash
./node_modules/.bin/vitest run src/components/chat/__tests__/RunOverviewPanel.test.ts
node --max-old-space-size=6144 ./node_modules/vue-tsc/bin/vue-tsc.js --noEmit
```

Expected: PASS.

### Task 3: Fix task-monitor timeline status colors

**Files:**
- Modify: `aiworker-ui/src/components/chat/RunOverviewPanel.vue`
- Test: `aiworker-ui/src/components/chat/__tests__/RunOverviewPanel.test.ts`

**Interfaces:**
- Consumes: Existing `entry.status` class on each timeline `<li>`.
- Produces: Status colors apply to the dot without changing timeline markup or state logic.

- [x] **Step 1: Add a timeline entry to the existing test fixture and assert the status class**

Use a completed non-delegation tool segment alongside the existing delegation segment:

```ts
{
  id: 'tool-1',
  type: 'tool_call',
  toolName: 'read_file',
  status: 'completed',
}
```

After mount, assert:

```ts
expect(document.querySelector('.run-overview__timeline-item.completed .run-overview__timeline-dot'))
  .not.toBeNull()
```

- [x] **Step 2: Run the focused test**

Run: `./node_modules/.bin/vitest run src/components/chat/__tests__/RunOverviewPanel.test.ts`

Expected: PASS for structure; the selector correction is validated by the browser computed-style check after implementation.

- [x] **Step 3: Correct the selectors**

Replace descendant selectors that require a class on the dot:

```css
.run-overview__timeline-dot.completed { background: var(--mc-success); }
.run-overview__timeline-dot.awaiting_approval { background: var(--mc-warning); }
.run-overview__timeline-dot.error { background: var(--mc-danger); }
```

with selectors based on the actual status-bearing parent:

```css
.run-overview__timeline-item.completed .run-overview__timeline-dot { background: var(--mc-success); }
.run-overview__timeline-item.awaiting_approval .run-overview__timeline-dot { background: var(--mc-warning); }
.run-overview__timeline-item.error .run-overview__timeline-dot { background: var(--mc-danger); }
```

- [x] **Step 4: Verify in the running UI**

Use the existing in-app Browser DOM/computed-style inspection to confirm a completed timeline dot resolves to the success color. Do not switch browser backends if screenshots remain unavailable.

### Task 4: Parse message content parts once per history view

**Files:**
- Modify: `aiworker-server/src/main/java/com/aiworker/workspace/conversation/ConversationService.java`
- Modify: `aiworker-server/src/main/java/com/aiworker/workspace/conversation/controller/ConversationController.java`
- Test: `aiworker-server/src/test/java/com/aiworker/workspace/conversation/ConversationServiceExternalViewTest.java`
- Test: `aiworker-server/src/test/java/com/aiworker/workspace/conversation/ConversationServiceRenderMessageContentTest.java`

**Interfaces:**
- Consumes: Existing `parseMessageParts(MessageEntity)` and `renderMessageContent(MessageEntity, boolean)`.
- Produces: `renderMessageContent(MessageEntity, List<MessageContentPart>, boolean)` and a service method for converting an already-loaded paginated list to internal views.

- [x] **Step 1: Add focused tests for the overloads**

For internal views, mock/spy `parseMessageParts` and verify it is invoked once per message while the rendered content and structured parts match the existing behavior. For external views, retain assertions that `path` is null in both structured parts and rendered text.

- [x] **Step 2: Run the focused tests before implementation**

Run with JDK 21 from the repository root:

```bash
mvn -f pom.xml -pl aiworker-server -am test -DskipTests=false -Dtest=ConversationServiceExternalViewTest,ConversationServiceRenderMessageContentTest -Dsurefire.failIfNoSpecifiedTests=false
```

Expected: new overload tests fail to compile or fail because the overload does not exist.

- [x] **Step 3: Extract the rendering core**

Keep the existing public methods as delegating entry points, and add:

```java
public String renderMessageContent(MessageEntity message, List<MessageContentPart> parts, boolean includePath)
```

The existing `renderMessageContent(message, includePath)` delegates with `parseMessageParts(message)`. The new method contains the former rendering body and uses the supplied parts. Preserve JSON fallback and path-handling branches exactly.

- [x] **Step 4: Reuse parsed parts in all list conversions**

Use the same parsed list for `MessageVO.from(...)` and rendering:

```java
.map(message -> {
    List<MessageContentPart> parts = parseMessageParts(message);
    return MessageVO.from(message, parts, renderMessageContent(message, parts, true));
})
```

Apply the same pattern in `listMessageViews`, `toExternalMessageViews`, and the paginated controller path. External rendering continues to mutate only the parsed part instances by setting `path` to null before calling the renderer with `includePath=false`.

- [x] **Step 5: Run focused tests**

Run the same Maven command from Step 2.

Expected: PASS; rendering and external sanitization remain unchanged.

### Task 5: Remove redundant webchat existence query and targeted stream-status update

**Files:**
- Modify: `aiworker-server/src/main/java/com/aiworker/workspace/conversation/ConversationService.java`
- Test: `aiworker-server/src/test/java/com/aiworker/workspace/conversation/ConversationServiceWebchatVisibilityTest.java`
- Create if needed: `aiworker-server/src/test/java/com/aiworker/workspace/conversation/ConversationServiceStreamStatusTest.java`

**Interfaces:**
- Consumes: Existing `ConversationMapper`, ownership/workspace checks, and `LambdaUpdateWrapper`.
- Produces: One SELECT for webchat get-or-create and one UPDATE for stream status plus the existing audit timestamp, with the same no-op behavior for missing rows.

- [x] **Step 1: Add query-count and preservation tests**

Webchat tests must verify:
- A new conversation is inserted once and receives caller-supplied session/title only on creation.
- An existing conversation is selected once and its session/title are not overwritten.
- Existing ownership/workspace validation still runs.

Stream-status tests must verify:
- A matching conversation is updated without a preceding SELECT.
- A missing conversation causes no exception and no insert.

- [x] **Step 2: Run the focused tests before implementation**

Run with JDK 21:

```bash
mvn -f pom.xml -pl aiworker-server -am test -DskipTests=false -Dtest=ConversationServiceWebchatVisibilityTest,ConversationServiceStreamStatusTest -Dsurefire.failIfNoSpecifiedTests=false
```

Expected: FAIL on redundant query expectations / missing targeted update.

- [x] **Step 3: Return creation state from the existing get-or-create query**

Introduce a private result holder containing `ConversationEntity conversation` and `boolean created`. Move the current select/insert/validation body into a private helper used by both public `getOrCreateConversation` and the webchat overload. The webchat method uses `created` instead of issuing its own existence SELECT. Public method signatures remain unchanged.

- [x] **Step 4: Replace stream-status read/modify/write**

Use:

```java
conversationMapper.update(null, new LambdaUpdateWrapper<ConversationEntity>()
        .eq(ConversationEntity::getConversationId, conversationId)
        .set(ConversationEntity::getStreamStatus, streamStatus)
        .set(ConversationEntity::getUpdateTime, LocalDateTime.now()));
```

This preserves the missing-row no-op, writes only the status and audit timestamp columns, and retains the previous `updateTime` refresh behavior of `updateById`.

- [x] **Step 5: Run focused tests and inspect generated SQL behavior**

Run the same Maven command from Step 2.

Expected: PASS.

### Task 6: Use virtual threads for legacy agent SSE subscriptions

**Files:**
- Modify: `aiworker-server/src/main/java/com/aiworker/agent/controller/AgentController.java`

**Interfaces:**
- Consumes: Java 21 `Executors.newVirtualThreadPerTaskExecutor()`.
- Produces: Same `SseEmitter` lifecycle with a virtual-thread-per-subscription executor instead of an unbounded cached platform-thread pool.

- [x] **Step 1: Replace the executor declaration**

```java
private final ExecutorService sseExecutor = Executors.newVirtualThreadPerTaskExecutor();
```

- [x] **Step 2: Compile and run agent controller tests**

Run with JDK 21:

```bash
mvn -f pom.xml -pl aiworker-server -am test -DskipTests=false -Dtest='AgentController*Test' -Dsurefire.failIfNoSpecifiedTests=false
```

Expected: PASS. SSE completion/error callbacks and emitter timeout remain unchanged.

### Task 7: Full verification and regression review

**Files:**
- Review all modified files; do not add unrelated changes.

- [x] **Step 1: Frontend focused and full verification**

From `aiworker-ui`:

```bash
./node_modules/.bin/vitest run
node --max-old-space-size=6144 ./node_modules/vue-tsc/bin/vue-tsc.js --noEmit
./node_modules/.bin/eslint src
node scripts/check-snowflake-precision.mjs
node --max-old-space-size=6144 ./node_modules/vite/bin/vite.js build
```

Expected: all tests/typecheck/lint/build pass; only pre-existing warnings may remain.

- [x] **Step 2: Backend full verification**

From the repository root with JDK 21:

```bash
JAVA_HOME="/d/Software Install Package/Java/jdk-21" PATH="/d/Software Install Package/Java/jdk-21/bin:$PATH" mvn -f pom.xml -pl aiworker-server -am test -DskipTests=false
```

Expected: BUILD SUCCESS.

- [x] **Step 3: Diff and whitespace review**

Run:

```bash
git diff --check
git status --short
git diff --stat
```

Expected: no whitespace errors; only planned files plus the user's pre-existing MCP/task-monitor changes are present.

- [x] **Step 4: Browser regression check**

Using the existing in-app Browser tab, inspect chat controls and task-monitor timeline computed styles. Confirm:
- Header/conversation buttons have accessible names.
- Overflow button `aria-expanded` follows menu state.
- Timeline completed/error dots use success/danger colors.
- Collapse/expand remains controlled by `MainLayout.vue`.

If the Browser panel is hidden, report DOM/computed-style results and explicitly state that screenshot-based visual verification was unavailable.

- [x] **Step 5: Final report**

Report changed behavior-preserving optimizations, exact verification commands/results, deferred items and reasons, and any remaining warnings. Do not commit.
