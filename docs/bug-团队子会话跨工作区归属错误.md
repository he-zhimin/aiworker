# Bug 报告 · 团队任务子会话跨工作区归属错误

> 日期: 2026-09-04
> 现象: 前端报「会话不属于当前工作区」
> 版本: feat/ai-coding-pipeline
> 状态: 待修复（后修）

---

## 一、现象

在 SRM 域工作区（`2093966369445474305`）打开/继续某团队任务对话时，前端报错：

```
发生了未知错误
会话不属于当前工作区
```

后端日志对应：

```
[Conversation] Cross-workspace conversationId collision: id=team-task-<uuid> owner=1 requested=2093966369445474305
```

`owner=1`（通用工作区）而 `requested` 是 SRM 域工作区 → `ConversationService` 判定跨工作区冲突，拒绝写入。

## 二、根因（代码链）

`TeamDispatchService.runTask()` 在为团队任务创建成员执行子会话时，**没有传入团队所属 workspaceId**，导致新会话落到默认 workspace 1。

**代码位置与链路**

1. `aiworker-server/src/main/java/com/aiworker/team/service/TeamDispatchService.java:164`
   ```java
   String childConvId = "team-task-" + IdUtil.fastSimpleUUID();
   conversationService.createChildConversation(childConvId, memberId, "system",
           null, task.getLeadConversationId());   // ← workspaceId 传 null
   ```

2. `ConversationService.createChildConversation(childConversationId, agentId, username, workspaceId, parentConversationId)`
   - 直接把 `workspaceId` 透传给 `getOrCreateConversation`（`ConversationService.java:446`）

3. `ConversationService.getOrCreateConversation(...)` 新建会话时：
   ```java
   conv.setWorkspaceId(workspaceId != null ? workspaceId : 1L);   // 默认 1
   ```
   （`ConversationService.java:345`）

**结论**：任何 `team-task-*` 子会话新建时，`workspaceId=null` → 落进 workspace 1。若团队本体在其它工作区（如 SRM 域），子会话与团队工作区不一致；一旦会话已存在且归属 1，在其它工作区继续对话即撞跨工作区拒绝逻辑（`ConversationService.java:350-362`）。

> 注：`team-task-` 前缀每次用 UUID 新建，因此每次任务子会话都是新 ID，不会跟「别的工作区的同名旧会话」撞——但**同一个** `team-task-*` 会话，在错误工作区继续对话就会撞。

## 三、影响范围

- 在非 workspace 1 的团队（如 SRM 域团队）发起任务时，成员执行会话落在 workspace 1。
- 用户在团队所属工作区（SRM 域）查看/继续任务 → 报「会话不属于当前工作区」。
- 若切回 workspace 1 可见成员进展（会话实际在 1），但团队本体归属被割裂，体验混乱。

## 四、修 bug 建议（最小改动）

在 `TeamDispatchService.runTask()` 处，把团队所属 workspace 传给子会话创建。需从 `teamId` 查出团队：`teamService.getTeamById(teamId).getWorkspaceId()`，然后：

```java
Long teamWsId = teamService.getTeamWorkspaceId(teamId);   // 需新增或复用查询
conversationService.createChildConversation(childConvId, memberId, "system",
        teamWsId, task.getLeadConversationId());
```

同时考虑：
- `runTask(String teamId, ...)` 已在 `requestDispatch` 处有 `teamId`，可直接在 dispatch 前解析一次或方法内查。
- 检查 `TeamDispatchService` 其它 `conversationService` 调用是否也需要带 workspace。

## 五、复现

1. 建一个归属 SRM 域（`2093966369445474305`）的团队。
2. 由 lead（或 admin 从 dashboard）发起一个任务。
3. 成员执行会话生成 `team-task-<uuid>`（落 workspace 1）。
4. 在 SRM 域工作区打开该任务 → 报错。

## 六、本次临时缓解（未经修复前的绕开方案）

- 前端切回 **workspace 1** 继续该任务对话（成员执行会话在 1，可正常查看进展）。
- 根因未修，后续在非 workspace 1 团队发任务仍会重演。

---

_记录于 2026-09-04。此文档供后续修复使用。_
