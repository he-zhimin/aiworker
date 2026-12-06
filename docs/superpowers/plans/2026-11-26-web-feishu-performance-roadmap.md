# AIWorker Web + 飞书 高并发与体验优化路线图（单租户版）

> **For agentic workers:** 本文件是**项目级路线图**，覆盖两个入口（Web / 飞书）与一条共享运行时链路。按 writing-plans 的 scope 规则，每个阶段开工前必须再生成一份**单阶段任务级计划**（含 TDD 步骤、具体代码、提交点），使用 superpowers:subagent-driven-development 或 executing-plans 执行。

**Supersedes:** `2026-11-26-aiworker-optimization-roadmap.md`。本版**移除多租户改造**，新增「并发/性能/体验」一级目标，优先级重排为：Web 入口 → 飞书对接 → 共享运行时可靠性。

**Goal:** 在单租户前提下，把 Web 浏览器入口与飞书渠道做成高并发、低延迟、可恢复的交付面；同时保证长会话、弱网、突发流量下体验不退化。

**Architecture:** 保持 Java 21 + Spring Boot 单体与现有虚拟线程模型不变。新增 `ChatConcurrencyGuard`（准入）、`StreamSubscriber`（非阻塞广播）、`FeishuRateLimiter` / `FeishuSendQueue`（渠道隔离）三个横切组件；不引入 Redis/Kafka/ES，所有持久化落数据库。前端只做增量渲染与分页，后端不做全量重放。

**Tech Stack:** Java 21、Spring Boot 3.5、Spring AI 1.1.8、MyBatis-Plus、Flyway（h2/mysql/kingbase）、Micrometer、Vue 3 + TS + Vite、飞书 oapi-sdk。

**Spec:** 2026-11-26 对话需求：「暂时不做多租户，主要做浏览器入口和飞书对接；优化后整个版本在并发、性能、使用体验上也要兼顾」。

## Global Constraints

- 不新增数据库中间件；分布式协调只用 DB 行锁 + ShedLock。
- 新迁移从 **V191** 起编号；每个版本必须同时提供 h2/mysql/kingbase 三份**幂等 DDL**（参考 `V190` 的 information_schema 写法）；已应用迁移禁止改 checksum。
- 所有新能力必须可通过 `aiworker.<module>.*` 配置关闭并回退到旧行为。
- 所有外部 IO（模型、飞书 API、MCP、HTTP 工具）必须有显式超时；禁止无界队列、无界平台线程池。
- 不改变 SSE 事件名与语义（前端已依赖）；只允许**新增**事件字段/事件类型。
- 后端每个阶段结束必须 `mvn -pl aiworker-server -am -DskipTests package` 通过并跑相关单测；前端改动必须 `pnpm test` + `pnpm build` 通过。
- 飞书相关改动必须同时覆盖 WebSocket 与 Webhook 两种接入模式。

---

## 现状证据（决定优先级）

| 位置 | 现状 | 风险 |
|---|---|---|
| `ChatStreamTracker.broadcast()` | 持 `state.lock` 对 N 个订阅者逐个同步 `send` | 一个慢客户端阻塞整会话广播 |
| `ChatStreamTracker` 心跳 | 单线程调度所有会话 | 会话数上升后心跳漂移 |
| `ChatStreamTracker.runs` | 进程内 Map，无全局容量上限 | 突发流量无保护，OOM 风险 |
| `ChatController` SSE | 无准入限流；`lastEventId` 只读 body | 突发流量打满模型/DB；标准重连不生效 |
| `WebChatController:106` | `Executors.newCachedThreadPool()` | 无界平台线程 |
| `ChatConsole.vue` | 4s 轮询全量 `/messages`；消息列表无虚拟滚动 | 长会话卡顿、DB/网络放大 |
| `ConversationController` 消息列表 | 无 limit 即全量返回 | 1000+ 消息一次传输 |
| 飞书 token | 两套 token；手写刷新无锁 | 并发刷新风暴 / 401 |
| 飞书 HTTP | 多数 `send*` 未设请求超时 | 线程被慢请求挂死 |
| 飞书发送 | 无 QPS 限流、无发送队列、失败仅 warn | 429 雪崩、消息静默丢失 |
| 飞书去重 | 进程内 `LinkedHashMap` | 多实例/webhook 重复处理 |
| 飞书 Webhook | 无签名校验、无 AES 解密 | 可伪造事件；开加密即解析失败 |
| 飞书 WS 回调 | SDK 线程内同步做 HTTP/DB/STT | 事件处理串行、易超时 |

---

## 阶段总览

| 阶段 | 主题 | 周期（2 人） | 依赖 | 退出标准 |
|---|---|---|---|---|
| P0 | 并发护栏与基线 | 1 周 | 无 | 200 并发不雪崩；拒绝可解释；有基线指标 |
| P1 | SSE 广播与长会话体验 | 2 周 | P0 | 慢客户端不影响他人；1000 消息首屏 <1s |
| P2 | 飞书稳定性与并发 | 2 周 | P0 | 发送成功率 >99.5%；token/限流/重试可控 |
| P3 | 飞书体验与安全 | 1.5 周 | P2 | 流式卡片不卡消费线程；webhook 可验签解密 |
| P4 | 容量与多实例就绪 | 2 周 | P1/P2 | 双实例无粘性；重启可恢复 |
| P5 | 压测与 SLO 闭环 | 持续 | P1–P4 | 有压测脚本、看板与回归门槛 |

---

## P0：并发护栏与基线（1 周）

**Status:** 已完成（2026-11-26）。改动：`ChatConcurrencyGuard`、`ChatController`、`WebChatController`、`ChatStreamTracker`、`application.yml`；新增 8 个单测并通过。

### Task 0.1 对话准入限流（ChatConcurrencyGuard）

**Files:**
- Create: `aiworker-server/src/main/java/com/aiworker/channel/ChatConcurrencyGuard.java`
- Create: `aiworker-server/src/test/java/com/aiworker/channel/ChatConcurrencyGuardTest.java`
- Modify: `aiworker-server/src/main/java/com/aiworker/channel/web/ChatController.java`（普通对话 + 审批重放两处）
- Modify: `aiworker-server/src/main/java/com/aiworker/channel/webchat/WebChatController.java`

**Interfaces:**
- Produces: `ChatConcurrencyGuard.Permit tryAcquire(String owner)`；`Permit.close()` 幂等。
- Config: `aiworker.chat.concurrency.max-concurrent`（默认 64）、`max-per-owner`（默认 4）。

**Steps:**
- [ ] 写失败测试：全局上限、单用户上限、重复 close 不重复释放。
- [ ] 实现 `Semaphore` + `ConcurrentHashMap<String, AtomicInteger>`；超限返回 null 并计数 `aiworker.chat.rejected{reason}`。
- [ ] `ChatController` 在 `streamTracker.register` 前获取；失败走 `sendErrorDoneAndComplete`，不注册流、不写用户消息。
- [ ] 审批重放路径同样在 register 前获取。
- [ ] `WebChatController` 在解析 visitorId 后获取；失败走 `sendErrorAndComplete`。
- [ ] Permit 在 `emitter.onCompletion/onTimeout/onError` 中释放（幂等），避免泄漏。
- [ ] 跑测试与编译。

**Acceptance:** 单用户第 5 个并发请求收到明确错误事件；第 1 个结束后可再次进入；服务重启无残留（纯内存）。

### Task 0.2 WebChat 线程池收敛

**Files:** Modify `WebChatController.java:106`

- [ ] `newCachedThreadPool()` → `newVirtualThreadPerTaskExecutor()`。
- [ ] 与 `ChatController` 的线程模型一致，补一行理由注释。

**Acceptance:** 压测下不再出现平台线程数线性增长。

### Task 0.3 SSE 标准重连头

**Files:** Modify `ChatController.java`（`chatStream` 签名与 lastEventId 解析）

- [ ] 新增 `@RequestHeader(value="Last-Event-ID", required=false) String lastEventIdHeader`。
- [ ] 优先 body `lastEventId`，其次 header，最后 0。
- [ ] 抽出 `resolveLastEventId(Long, String)` 并写单测。

**Acceptance:** 浏览器/代理按 SSE 标准自动重连时能正确去重。

### Task 0.4 心跳调度扩容

**Files:** Modify `ChatStreamTracker.java:464-470`

- [ ] 单线程 → `newScheduledThreadPool(2)`，线程命名 `stream-heartbeat-{n}`，daemon。
- [ ] 保证 `startHeartbeat` 的幂等判断不变。

**Acceptance:** 200 会话心跳间隔抖动 < 1s。

### Task 0.5 基线观测

**Files:** Modify `ChatStreamTracker.markFirstTokenReceived`；`ChatConcurrencyGuard`

- [ ] 首 token 到达时输出 `[SSE] first-token conversation={} elapsedMs={}`。
- [ ] Guard 暴露 `active` gauge 与 `rejected` counter（Micrometer）。
- [ ] 运维文档补 4 个指标名（不新增页面）。

**Acceptance:** 压测时能从 `/actuator/metrics` 读到活跃流与被拒数。

---

## P0.5：入口排队 + 供应商隔舱 + 冷却抖动（已完成 2026-11-26）

**Status:** 已完成。改动：`ChatConcurrencyGuard`、`ChatController`、`ProviderBulkhead`（新）、`NodeStreamingChatHelper`、`AgentGraphBuilder`、`ProviderHealthTracker(Properties)`、`application.yml`、前端 `useStream/useChat/StreamLoadingBar` + 中英文案；新增/更新单测（Guard 10、Bulkhead 8、Health 15）全部通过。

### Task 0.6 Web 有界排队（队列位置事件）

**Files:**
- Modify: `ChatConcurrencyGuard`（`acquire(owner, maxWait, cancelled, onWaiting)`，FIFO ticket + lock/condition，EWMA 估算等待时长）
- Modify: `ChatController`（准入/注册/attach 全部移入 `sseExecutor`，先返回 emitter；新增 `queued` SSE 事件；回调改为 `AtomicReference<Permit>` + `clientGone`）
- Modify: `useStream.ts` / `useChat.ts` / `StreamLoadingBar.vue` / `zh-CN.ts` / `en-US.ts`

**Config:** `aiworker.chat.concurrency.queue-wait-ms`(3000)、`queue-capacity`(256)、`queue-poll-ms`(500)。

**行为：**
- 单用户超限仍即时拒绝（不排队）。
- 全局满员时 Web 回合最多排队 3s，每 500ms 推 `queued {ahead, queueSize, estimatedWaitMs}`；超时回 `error`（"当前排队人数较多，请稍后重试"）。
- 排队期间客户端断开 → `clientGone` 取消等待、不注册流、不写库。
- IM/飞书、WebChat 组件、审批续跑保持 fail-fast。

**Acceptance:** 并发打满时新回合显示"前面还有 N 个任务"，释放后 500ms 内被接纳；断开不占槽位（有单测覆盖超时/取消/队满）。

### Task 0.7 供应商隔舱（ProviderBulkhead）

**Files:**
- Create: `aiworker-server/src/main/java/com/aiworker/llm/failover/ProviderBulkhead.java`
- Create: `aiworker-server/src/test/java/com/aiworker/llm/failover/ProviderBulkheadTest.java`
- Modify: `NodeStreamingChatHelper`（主模型每次 attempt、备选链每跳各取一次 permit，拿不到即转备选）、`AgentGraphBuilder`（两处装配）

**Config:** `aiworker.llm.bulkhead.max-concurrent-per-provider`(8)、`queue-wait-ms`(500)、`requests-per-minute`(0=关)、`tokens-per-minute`(0=关，按 prompt 字符/4 粗估)。
**Metrics:** `aiworker.llm.bulkhead.inflight{provider}`、`aiworker.llm.bulkhead.rejected{reason=concurrency|rpm|tpm}`。

**Acceptance:** 单 provider 并发被压在 8；500ms 拿不到槽位直接走备选链；RPM/TPM 超限时拒绝且不污染计数器（有单测）。

### Task 0.8 冷却抖动

**Files:** Modify `ProviderHealthTracker` / `ProviderHealthProperties`

- 阈值触发的冷却追加 0–20% 随机延长（`cooldown-jitter-ratio`），避免多节点同刻重探。
- 供应商明确给出的 `Retry-After` 窗口不做抖动、只允许延长。

**Acceptance:** 基线冷却不被缩短；override 窗口保持原值（单测覆盖）。

---

## P1：SSE 广播与长会话体验（2 周）

### Task 1.1 非阻塞广播（每订阅者队列）

**Status:** 已完成（2026-11-26）。改动：新增 `StreamSubscriber`（有界队列 + 虚拟线程 drain + 丢弃/驱逐策略）、`ChatStreamTracker`（`subscribers` 改 `List<StreamSubscriber>`、`fanOut` 只入队、`attach` 重放改入队、`completeAfterDrain`/`sendToSubscriber`）、`ChatController`（完成前先排空；`error`/`done`/`stream_started` 走队列）、`WebChatController`（异常分支同样处理）、`application.yml`（`aiworker.stream.subscriber-queue.*`，顺带修正重复的 `chat:` 键导致 YAML 解析失败）。新增 `ChatStreamTrackerSlowConsumerTest`（4 例），SSE 相关测试全部通过。

**Files:**
- Modify: `ChatStreamTracker.java`（`RunState.subscribers` 改为 `List<StreamSubscriber>`）
- Create: `StreamSubscriber.java`（有界队列 + 单 drain 任务 + 丢弃策略）
- Create: `ChatStreamTrackerSlowConsumerTest.java`

**设计要点:**
- 控制事件（`done/error/tool_approval_requested/message_start/iteration_*`）**永不丢弃**：队满时挤掉最老的增量事件；若连可丢事件都没有（纯控制事件堆积），直接驱逐该订阅者——客户端带 `lastEventId` 重连回放，好过继续服务过期控制状态。
- 纯增量（`content_delta/thinking_delta/tool_result_chunk/tool_call_progress/heartbeat`）在队列满时丢弃并计数（`aiworker.sse.subscriber.dropped{event}`）；驱逐计数 `aiworker.sse.subscriber.evicted`。
- 广播路径只做入队，绝不调用 `emitter.send`；发送在该订阅者的虚拟线程中执行。
- 订阅者断开时取消 drain、移出列表；`completeAfterDrain` 保证排队中的 `done` 不会被 `emitter.complete()` 抢跑。
- 回退开关：`aiworker.stream.subscriber-queue.enabled=false` 恢复旧的同步直发路径。

**Acceptance:** 注入一个 5s 不读的慢客户端，同会话其他客户端 P99 广播延迟 < 20ms（`ChatStreamTrackerSlowConsumerTest.slowSubscriberDoesNotBlockOthers` 断言广播路径 < 200ms、健康订阅者收齐全部事件）。

### Task 1.2 消息分页 + 去除全量轮询

**Status:** 已完成（2026-11-26）。后端 `ConversationController.listMessages` 两个分页方向统一取 `limit+1` 判断 `hasMore`（去掉 `countMessages` 全表 COUNT），paged 响应新增 `nextCursor`（当前页最旧消息 id）；新增三方言幂等迁移 `V192__message_conv_id_index.sql`（`aiworker_message(conversation_id, id)`）。前端 `ChatConsole.vue` 首屏/切会话/深链回退全部改为 `{limit:50}` 分页并绑定 `MessageList` 的 `has-more/loading-older/@load-more`；`messageReconcile.ts` 新增 `mergeRecentPage`（增量刷新时保留已上拉加载的历史页）、`extractMessages` 透出 `nextCursor`；`MessageList.vue` 暴露 `captureScrollAnchor/restoreScrollAnchor`，上拉插入后视口不跳动。4s 轮询改为按 `messageCount + lastActiveTime` 变化触发 `/messages`，无变化时只问 `/status`；`running→idle` 转换补拉一次增量。测试：`ConversationControllerPagingTest`（4 例）+ `messageReconcilePaging.test.ts`（5 例）。

**Files:**
- `ConversationController`：paged 分支 `limit+1` + `nextCursor`；legacy 无参调用保持全量返回。
- `V192__message_conv_id_index.sql`（h2/mysql/kingbase，幂等）。
- `ChatConsole.vue`：分页状态、`loadOlderMessages`、轮询变化检测。
- `messageReconcile.ts`：`mergeRecentPage` + `nextCursor`。
- `MessageList.vue`：滚动锚点 API。

- [x] 默认 `limit=50`，返回 `nextCursor`。
- [x] 现有无参调用保持兼容（仅前端切换到分页）。
- [x] 4s 全量轮询改为：运行中只轮询轻量 `/status`，完成后拉增量。
- [x] DB 增加 `(conversation_id, id)` 复合索引（V192，三方言幂等；V191 已被 tool picker 迁移占用）。

**Acceptance:** 1000 消息会话首屏请求体 < 100KB；轮询 QPS 下降 > 80%。

### Task 1.3 前端虚拟滚动与流式渲染

**Status:** 已完成（2026-11-26，方案调整）。考虑到 Task 1.2 已把消息列表收敛为 50 条/页，真正做 JS 虚拟滚动（动态测高 + 锚点）收益低、回归风险高，改为浏览器原生方案 + 去掉 deep watch：
- `MessageList.vue` 每条消息包一层 `.message-row`，使用 `content-visibility: auto` + `contain-intrinsic-size: auto 140px`：离屏消息跳过 layout/paint，保留 DOM 与滚动高度，无 JS 测高逻辑。
- 自动贴底滚动从 `deep: true` 全列表遍历改为"尾部指纹"（条数 + 末条 id/status/content 长度/分段数），流式 token 期间不再遍历历史消息。
- 流式渲染已有节流（`useStreamingMarkdown` 按 `STREAM_RENDER_INTERVAL_MS` 合并）且 `streaming` 模式跳过代码高亮，本次未改动。

**未验证项：** 本机未起浏览器 + 后端做 1000 条会话的 60fps 实测与渲染计数断言；`content-visibility` 为渐进增强，老浏览器自动退化为全量渲染。

**Files:** `MessageList.vue`

**Acceptance（部分验证）:** DOM 结构层离屏消息不再参与 layout/paint；流式期间不再对全列表做 deep 遍历。

### Task 1.4 会话列表与统计查询

**Status:** 已完成（2026-11-26，游标分页调整）。`TokenUsageService.getSummary` 从"拉全量消息进内存"改为两条 SQL 聚合（`GROUP BY runtime_provider/runtime_model` 与 `CAST(create_time AS DATE)`，时间下界沿用入参，默认最近 30 天），VO 结构不变（byModel/byDate 排序后输出）。新增 `SlowQueryLoggingInterceptor`（`aiworker.db.slow-query-ms`，默认 500ms，<=0 关闭；只记语句 id + 单行 SQL，不记参数），由 MyBatis starter 自动装配。新增三方言幂等迁移 `V193__conversation_usage_indexes.sql`：`aiworker_conversation(workspace_id, last_active_time)`、`aiworker_message(role, create_time)`。

**游标分页说明：** 会话列表仍保留现有 `pinned, last_active_time` 偏移分页。侧栏展示的是全量滚动列表（不按页加载），Sessions 页支持跳页，改成 updated_at 游标需要同时重写前后端交互；在 1 万会话 + 新复合索引下收益不足，暂不做（若压测 P95 不达标再补）。

**Files:** `TokenUsageService.java`、`SlowQueryLoggingInterceptor.java`（新）、`SlowQueryLoggingInterceptorTest`、`TokenUsageServiceAggregationTest`（新）、`V193__conversation_usage_indexes.sql`（h2/mysql/kingbase）。

**验证（2026-11-26）:**
- `TokenUsageServiceAggregationTest` 通过（随机内存 H2，与项目其他集成测试一致；断言 1 行模型聚合、2 行日期聚合、无 token/非 assistant 消息被过滤）。注意：本地 `aiworker-server/data/aiworker` 是历史遗留库（schema 停在 V182 且 checksum 全量漂移），不可直接跑 `@SpringBootTest`；仓库根的 `./data/aiworker`（V190）校验和与当前脚本完全一致，仅待应用 V191–V193。
- 在根开发库副本上执行 V192/V193 的三个 `CREATE INDEX IF NOT EXISTS`，H2 全部成功且 `information_schema.indexes` 可查到。
- 慢 SQL 日志已在实际测试日志中观察到 `[SLOW-SQL] ... took 9ms (threshold 1ms)`。

- [x] token 统计改 SQL 聚合 + 时间下界。
- [x] 慢查询日志阈值 500ms。
- [ ] 会话列表按 `updated_at` 游标分页（本期不做，见上）。

**Acceptance:** 会话列表 P95 < 150ms（1 万会话）——补齐索引后待压测确认。

---

## P2：飞书稳定性与并发（2 周）

### Task 2.1 token 单飞刷新

**Status:** 已完成（2026-11-26）。`ReentrantLock` + 双检 + 提前 5 分钟刷新；刷新失败保留旧 token 并进入 30s 退避窗口，避免并发 401 风暴。SDK 客户端（`FeishuClientFactory`）自带独立 token 缓存，与手写 token 并存（已在工厂注释说明，内存成本可忽略）。

**验证：** `FeishuTokenRefreshTest` 2/2 —— 50 并发只触发 1 次 token 端点调用；失败后 30s 内不再重试且继续使用旧 token。

**Files:** `FeishuChannelAdapter.java:1084-1130`

- [ ] `ReentrantLock` + 双检 + 提前 5 分钟刷新窗口。
- [ ] 刷新失败保留旧 token 并退避，避免并发 401。
- [ ] SDK 客户端与手写 token 统一到一处。

**Acceptance:** 50 并发发消息只触发 1 次 token 刷新。

### Task 2.2 HTTP 超时与重试统一

**Status:** 已完成（2026-11-26）。新增 `sendApi(tag, requestBuilder)` 统一出口：connect 3s / 普通请求 10s / 上传下载 30s；429 与频控业务码（99991400/99991401）指数退避最多 2 次；401 强制刷新 token 一次后重试；其余错误原样返回。指标：`feishu.http.duration/timeouts/retries{reason}/errors{status}`。所有出站请求点（bot_info/reaction/contact_user/group_members/quoted_message/send_text/send_card/update_card/send_media/proactive_send）已切换。

**验证：** `FeishuHttpRetryTest` 4/4 —— 429 退避重试、业务频控码按限流处理、401 刷新后重试（tok-old→tok-new）、400 不重试。

**Files:** `FeishuChannelAdapter` 所有 `HttpRequest`

- [ ] 统一 connect 3s / request 10s；上传单独 30s。
- [ ] 429/频控码指数退避（最多 3 次），其余错误明确抛出。
- [ ] 超时与错误码计数埋点。

### Task 2.3 发送队列与限流

**Status:** 已完成（2026-11-26）。`FeishuRateLimiter`（令牌桶，`send_qps` 默认 45）+ `FeishuSendQueue`（按目标 id 哈希固定 lane，`send_workers` 默认 2、单 lane `send_queue_capacity` 默认 200）：同目标文本分片/卡片更新严格串行；普通消息队满丢弃并计数 `feishu.send.dropped`，审批卡 critical 最多等 30s、仍满则内联执行不丢；指标 `feishu.send.duration/rate_limited/queue_depth`。文本/卡片/卡片更新/媒体/主动推送均已入队（队列未初始化时回退直发）。

**偏差记录：** CardKit 流式卡片管理器（`FeishuStreamingCardManager`）仍直接调用 SDK，未经发送队列；拟并入 P3.1 流式卡片优化时统一。

**验证：** `FeishuSendQueueTest` 4/4（同目标串行、普通队满丢弃、critical 等待不丢、close 排水）+ `FeishuRateLimiterTest` 2/2。

**Files:**
- Create: `FeishuRateLimiter.java`（令牌桶，默认 45 QPS，可配）
- Create: `FeishuSendQueue.java`（每渠道有界队列 + 独立 worker）
- Modify: `FeishuChannelAdapter` 的 `sendOneTextChunk/sendCard/updateCard/uploadAndSendAttachment`

- [ ] 所有出站调用经队列；队列满时文本丢弃并告警，审批卡不丢。
- [ ] 每渠道 worker 数 2–4，与 WS 回调线程解耦。
- [ ] 指标：`feishu.send.duration`、`feishu.send.rate_limited`、`feishu.send.queue_depth`。

**Acceptance:** 20 QPS 持续 5 分钟无 429；突发 100 条不丢审批卡。

### Task 2.4 入站去重外置

**Status:** 已完成（2026-11-26）。默认仍为进程内实现；`aiworker.channel.dedup.store=db` 切换到 `aiworker_inbound_dedup` 表，`connection_mode=webhook` 的渠道由 `ChannelMessageRouter` 强制走 db（无需改配置）。DB 认领为「INSERT → 主键冲突时按 `claimed_at < now-ttl` 条件 UPDATE 接管」：两个节点同时重投只有一个能更新成功；任何 DB 异常 fail-open，去重永远不阻断消息。`@Scheduled` 每 10 分钟清理过期行。迁移编号实际为 **V194**（V192/V193 已被分页索引占用），三方言幂等 DDL 已提供。测试 `InboundDedupDbTest`（5 例，随机内存 H2：跨实例只认领一次、过期接管、cleanup 只删过期、空身份 fail-open、webhook 强制 db 绕过 memory 配置）通过；既有 `InboundMessageDeduplicatorTest`(12) 与 `ChannelMessageRouterInboundDedupTest`(4) 无回归。

**Files:** `InboundMessageDeduplicator.java`、`ChannelDedupProperties.java`、`ChannelMessageRouter.java`、`InboundDedupEntry.java`（新）、`InboundDedupMapper.java`（新）、V194 迁移（h2/mysql/kingbase，新）、`InboundDedupDbTest.java`（新）。

- [x] 默认仍用内存实现；`aiworker.channel.dedup.store=db` 时落库。
- [x] webhook 模式强制 db 实现。
- [x] 定时清理过期行。

**Acceptance:** 双实例同时收到同一条飞书事件，只处理一次。

### Task 2.5 Webhook 验签与解密

**Status:** 已完成（2026-11-26）。控制器改为接收原始 `String` 报文（`@RequestBody Map` 重新序列化会改变字节、签名必然失配），新增 `FeishuChannelAdapter.handleWebhookRaw(rawBody, timestamp, nonce, signature)`：
- `encrypt_key` 已配置时强制校验 `X-Lark-Request-Timestamp/Nonce/Signature`，缺失或不符 401；签名 = `sha256(timestamp+nonce+encrypt_key+body)`，常量时间比较；时间戳 ±5 分钟外视为重放。
- 请求体含 `encrypt` 时按 AES-256-CBC（key=SHA256(encrypt_key)，IV=密文前 16 字节，PKCS7）解密；解密失败 401。
- 配置了 `verification_token` 时比对 `header.token`（v1 回退顶层 `token`）。
- 校验失败抛 `FeishuWebhookAuthException`，控制器映射 401 且不进入路由；渠道未激活时仍保留 URL 验证兜底（从原始报文轻量取 challenge）。
- `handleWebhook(Map)` 保留为「已验签/已解密」入口供内部与单测使用。

**验证：** `FeishuWebhookSignatureTest` 8 例通过（有效签名、签名不符、缺头、过期时间戳、加密载荷解密、篡改密文 fail-closed、token 不符、token 匹配）。

**Files:** `FeishuChannelAdapter.java`、`ChannelWebhookController.java`、`FeishuWebhookAuthException.java`（新）、`FeishuWebhookSignatureTest.java`（新）。

- [x] 校验 `X-Lark-Request-Timestamp` + `X-Lark-Signature`（防重放窗口 5 分钟）。
- [x] `encrypt_key` 配置时 AES-CBC 解密 `encrypt` 字段。
- [x] 校验失败返回 401 且不进入路由。

**Acceptance:** 伪造请求被拒绝；开启加密后事件可正常解析。

### Task 2.6 WS 回调去阻塞

**Status:** 已完成（2026-11-26）。SDK 回调线程只做 `running`/app_id 校验后即投递到入站工作池（虚拟线程，`inbound_max_concurrent` 默认 64）；媒体下载 / STT / 联系人查询 / 路由全部在工作线程执行。permit 200ms 内拿不到时回退调用线程内联执行 —— 对平台形成背压而不是丢消息。表情反应从「每条消息 new Thread」改为共享有界反应池（2 线程 + 队列 500 + DiscardPolicy）。`sessionLocks` 在本适配器中不存在（无按会话锁表），确认无泄漏点：mention tracker 有定时清理，其余缓存均为 Caffeine 有界。

**验证：** `FeishuInboundDispatchTest` 3/3 —— 300ms 任务投递在 <50ms 内返回、池满时内联执行不丢、未启动时内联；飞书+channel 包回归 336 例仅 1 个既有 Windows 路径失败（`FeishuRecentFileCacheTest`，未改动代码）。

**未验证项：** 未做 7×24 长时间内存观测与真实 WS 流量 P99 采样。

**Files:** `FeishuChannelAdapter.java:752` 回调入口

**Acceptance:** WS 回调 P99 < 50ms；7×24 运行内存不增长。

---

## P3：飞书体验与安全（1.5 周）

### Task 3.1 流式卡片优化

**Status:** 已完成（2026-11-26）。`FeishuStreamingCardManager` 新增 `flushWithPolicy`：快照相等直接合并（不占平台配额）；非强制更新在 500ms 窗口内且新增 < 120 字符时跳过；强制更新与平台 120ms 最小间隔冲突时改为单任务调度的延迟刷新（`feishu-card-flush` 守护线程，合并后续请求，终态前取消），消费线程不再 `sleep`；终态路径保留同步 `flushTerminal`（失败重试语义不变），失败仍由适配器降级为普通消息。`@PreDestroy shutdown()` 关闭调度器。

**验证：** `FeishuStreamingCardManagerTest` 18/18（重复快照合并、150 字符提前刷新、平台间隔内零 sleep、终态一次性语义均覆盖）+ `FeishuProcessStreamTest` 7/7。

**偏差记录：** 流式卡片仍直接走 CardKit SDK，未经 `FeishuSendQueue`；原因见 Task 2.3——CardKit 更新有严格的 `sequence` 单调约束，套发送队列需把 sequence 分配移入队列线程，改动面大于本期收益，留作后续单独评估。

**Files:** `FeishuStreamingCardManager.java`

- [x] 只在内容变化超过阈值或 500ms 时更新；合并中间态。
- [x] `forceFlush` 的 `Thread.sleep` 移出消费线程。
- [x] 更新失败降级为「完成后一次性发全文」，不重复发消息。

### Task 3.2 审批卡 3 秒窗口

**Status:** 已完成（2026-11-26）。`ToolGuardCardHandler` 的 `wf-` 工作流审批改为「先 ack、再异步 resolve」：回调线程只做解码 / `getPending` / 身份校验，然后 `adapter.runAsync(...)` 把 DB 事务 + 事件广播交给入站虚拟线程池（`runAsync` 不占 inbound permit，避免与消息处理抢额度），立即返回「⏳ 已受理，正在批准/拒绝」toast + 灰色卡；异步 resolve 失败或已被他人处理时，用 `sendMessage` 补发文本（含审批单号与当前实际状态 / 异常原因）。Agent 审批路径保持同步：解码 → 请求者校验 → 注入合成 `/approve|/deny`，仍在数百毫秒内完成。

**验证：** `FeishuToolGuardCardHandlerTest` 6/6 —— resolve 前已返回 ack、成功后不重复发消息、竞争失败回显 `already_resolved`、异常回显单号 + 原因、无 chatId 安全跳过、非请求者点击不注入。

**Files:** `ToolGuardCardHandler.java`、`FeishuChannelAdapter.java`（`runAsync` 入口）

- [x] 收到回调立即 ack，再异步做 DB resolve；
- [x] resolve 失败用 toast + 补发文本兜底。

### Task 3.3 富媒体与群聊

**Status:** 已完成（2026-11-26）。

- **上传重试**：`FeishuMediaUploader` 新增 `uploadWithRetry`（最多 2 次、300ms 线性退避，中断即止）：SDK 网络异常/超时与飞书频控码（99991400/99991401/99991403）重试一次；尺寸/格式/权限等业务拒绝立即失败。SDK 客户端已设 30s 请求超时（Task 2.1 同批）。重试可能留下孤儿 media（首次其实已成功），不可见且无害，换取用户不必重传。
- **群聊 @ / 多机器人别名**：复核确认已是并发安全的既有实现 —— `chatBotAliases` 为 `ConcurrentHashMap<String, Set>` + `newKeySet()`，`MentionTrack.seenIds` 同为并发集合，`matched` 为 volatile；别名按 chatId 隔离、单条投递才学习、`CHAT_ALIAS_MAX` 截断、`MENTION_TRACK_TTL_MS` 定期淘汰。引用回复上下文走 `sendApi`（10s 超时 + 429 退避），缓存有容量上限。未发现需要改造的锁竞争点。
- **大文件分片**：确认飞书 IM 的 `/im/v1/files` 是单请求上传（SDK 2.7.1 未暴露 IM 分片上传接口），硬上限 30MB；`FeishuSizePolicy` 已在下载/压缩前拒绝并给出「当前 x.xxMB / 上限 30MB，请压缩或拆分」的面向用户提示，图片 >10MB 自动降级为文件。无需引入分片。

**验证：** `FeishuMediaUploaderRetryTest` 4/4（瞬时重试成功、业务拒绝不重试、网络错误两次后抛出、首次成功只打一次）+ `FeishuMentionTest` 30/30（别名学习 / 群隔离 / 共同 @ 的人不误学 / TTL）+ `FeishuSizePolicyTest` 9/9。

**Files:** `FeishuMediaUploader.java`

- [x] 图片/文件上传超时与重试；
- [x] 群聊 @、引用回复、多机器人别名的并发安全（复核已有并发容器实现，补回归验证）；
- [x] 大文件分片策略确认与上限提示（IM 无分片接口，30MB 硬上限已前置拦截）。

---

## P4：容量与多实例就绪（2 周）

> 迁移编号已顺延：V192/V193 被分页索引占用，V194 被入站去重占用；4.1 起从 **V195** 开始。

### Task 4.1 SSE 事件持久化与跨节点 relay

**Status:** 已完成（2026-11-26）。新增 `ChatEventStore`（`aiworker.stream.event-store.enabled`，默认 **false** 单实例不落库）：`ChatStreamTracker.broadcast` 在写入内存 buffer 的同一把锁内把可回放事件投递到有界队列（50k），单虚拟线程每 200ms 批量落 `aiworker_chat_event`；心跳/进度/`skipBuffer` 事件不入库；落库失败与队满都**只丢事件不阻塞流式**，按 256 次限频告警。`attachFromStore` 作为 `ChatController` 重连兜底：本节点无 RunState 时按 `seq > lastEventId` 从库里回放；已含 `done` 的直接排空后关闭，仍在其他节点运行的则每秒轮询续传（5s 心跳、30 分钟上限）。已有 `seq` 即 SSE `id:`，前端 lastEventId 续传语义不变。

**验证：** `ChatEventStoreTest` 6/6（关闭即零 DB、批量落库字段保真、null payload、seq 查询映射、insert 失败不影响流式、shutdown 关闭入口）+ `ChatStreamTrackerEventStoreTest` 5/5（seq 对齐、心跳不落库、完成流跨节点回放、本地 RunState 优先、空库不兜底）+ `ChatEventStoreDbTest` 2/2（V195 建表 / `LIMIT` 查询 / 保留期清理只删过期）；回归 `ChatStreamTrackerCleanupTest` 7/7、`ChatControllerLastEventIdTest`。

**偏差记录：** 未做「delta 合并后落库」——合并会改变回放事件粒度，需前端感知；改为**批量写**（一次 flush 聚合最多 256 行）降低往返，单行语义与内存回放完全一致。V195 已被本任务占用，4.2 顺延 V196。

**Files:**
- Create: `V195__chat_event_store.sql`（h2/mysql/kingbase）
- Create: `ChatEventStore.java`、`repository/ChatEventEntity.java`、`repository/ChatEventMapper.java`
- Modify: `ChatStreamTracker.java`（persist + `attachFromStore` + `tailStore`）、`ChatController.java`（重连兜底）

- [x] 单实例默认仍走内存；多实例开关打开后事件落库。
- [x] 重连按 `(conversation_id, seq)` 回放，跨节点可恢复。
- [~] 写放大控制：delta 合并后落库（每 500ms 或 2KB）→ 改为 200ms/256 行批量写，不合并载荷。

### Task 4.2 运行租约

**Status:** 已完成（2026-11-26）。新增 `ChatRunLeaseService`（`aiworker.stream.run-lease.enabled`，默认 **false**）：抢锁用条件 UPDATE（本人持有或 `lease_until < now` 时覆盖），无行则 INSERT 由唯一键裁决；`DuplicateKeyException` 判为他节点持有返回 false，其余 DB 异常**失败开放**（重复生成可恢复，丢消息不可恢复）。`ChatController` 在新请求拿到并发许可后 `acquireRunLease`，抢不到则回 `error{errorType:"run_elsewhere"}` + `done{status:"run_elsewhere"}` 并关闭本条 SSE，提示「正在其他节点生成回复，正在为你重连」；审批恢复走 `adoptRunLease`（无条件接管），保持既有的跨节点审批行为。`ChatStreamTracker` 在心跳中续约（`done` 后停止）、在 `complete` / `completeAndConsumeIfLast` / 陈旧清理 / `forceRecycle` 释放；`@Scheduled` 每小时清理过期 >1h 的租约。前端 `useChat` 对 `run_elsewhere`（error 与 done 两路，带 pending 定时器去重）自动 `reconnect:true` 重连，最多 3 次（300/600/900ms），耗尽才走普通失败 UI，期间保留占位气泡与 `currentAssistantId`。

**验证：** `ChatRunLeaseServiceTest` 9/9（关闭零 DB、本人/过期覆盖无需 INSERT、空行 INSERT、他节点存活拒绝、DB 异常放行、`forceAcquire` 撞唯一键后重试覆盖、续约/释放/清理均按 owner 限定；Mockito 环境需 `TableInfoHelper.initTableInfo` 注册 Lambda 元数据）+ `ChatRunLeaseDbTest` 4/4（真实 H2：独占与释放交接、过期接管、释放仅删本人行、清理只删 >1h）；回归 `ChatStreamTracker*`/`ChatEventStore*`/`ChatController*` 共 62/62；前端 `vue-tsc --noEmit` 通过。

**偏差记录：**
- 前端自动重连未在浏览器/双节点环境实测（本轮未起前后端联调环境），仅类型检查 + 逻辑审阅；`run_elsewhere` 依赖 `event-store.enabled=true` 才能真正回放，若只开租约不开事件库，重连会落到 `stream_not_local` 普通错误。
- 租约是**过期接管**而非 fencing：旧节点若只是长时间卡顿（未崩溃）仍可能在租约被接管后继续输出。当前用 60s TTL + 心跳续约把窗口压到心跳间隔级，未引入单调 fencing token（多实例场景下代价高于收益）。
- 审批恢复选择无条件接管，语义上是「审批到达哪个节点就由哪个节点继续」，与 4.1 的事件回放配合；若原节点仍在心跳，接管后原节点 `renew` 会打印告警但不影响结果。

**Files:**
- Create: `V196__chat_run_lease.sql`（h2/mysql/kingbase）
- Create: `ChatRunLeaseService.java`、`repository/ChatRunLeaseEntity.java`、`repository/ChatRunLeaseMapper.java`
- Modify: `ChatStreamTracker.java`（acquire/adopt/renew/release 钩子）、`ChatController.java`（`run_elsewhere` 分支 + 审批 `adoptRunLease`）、`aiworker-ui/src/composables/chat/useChat.ts`（`run_elsewhere` 自动重连）

- [x] 抢不到租约的节点返回 `run_elsewhere`，且 `acquire/adopt/renew/release` 全链路已接线。
- [x] 节点崩溃后租约过期可接管。
- [x] 前端自动重连（最多 3 次）；耗尽后退化为普通错误。

### Task 4.3 缓存与连接池

**Status:** 已完成（2026-11-26）。逐项结论：

1. **账号热点缓存：已实现。** 新增 `AuthUserCache`（Caffeine，`aiworker.auth.user-cache.*`：enabled 默认 true、`ttl-seconds=60`、`max-size=5000`）。`AuthService.findByUsername` 走缓存——鉴权链路一次请求会解析 1–3 次用户（`JwtAuthFilter` / `WorkspaceAccessInterceptor` / `AgentAccessInterceptor` / 控制器），高并发 SSE 下这部分点查是纯粹的空转。**登录与改密校验仍直查**（`login` 自带查询、`verifyCurrentUserPassword` 走 selectById），缓存不参与凭据判断；写入口 `createUser/deleteUser/resetPassword/changePassword/updateAvatar` 与 `AgentAccessService.replaceAccess`（agent_scope）均主动失效，TTL 只做兜底。缓存实体按只读契约共享（类注释已写明），改动必须经 `AuthService`。
2. **会话/技能缓存：评估后不改。** 技能已有 `SkillRuntimeService`（5 分钟 + workspace 事件失效），工作区已有 `WorkspaceService`/`WorkspaceLookupCache`；会话行则是**每轮都会被写**（`updateConversationModel` 钉住模型），加缓存只会每次失效，剩下的读是 `conversation_id` 唯一索引点查，收益抵不上失效复杂度。保留现状并记录，避免为「缓存」而缓存。
3. **Hikari：不动。** 现网默认 30 + `leak-detection-threshold=60s` + `HikariPoolMonitor`（30s 打点、80% 且排队告警）。按计划「默认 30 不动，给出证据再改」——调参依据留给 P5 压测的等待队列/获取耗时数据。
4. **模型调用连接池：已实现。** 新增 `LlmHttpClient`：进程级共享两个 JDK `HttpClient`（默认版本 + 钉死 HTTP/1.1 版本，供 vLLM/lmstudio/ollama 等自托管兼容端点）。OpenAI 兼容与 Anthropic 的同步 `RestClient`、流式 `WebClient` 原先各 build 一个 client（每个 agent×model 一套连接池、彼此不可复用），现统一复用共享实例；读超时仍由 request factory/connector 按模型注入，互不串扰。Claude Code builder 通过复用 Anthropic 的同名方法一并生效。

**验证：** `AuthUserCacheTest` 4/4（命中不落库、失效重查、关闭即直查、空用户名短路）+ `AuthServiceUserCacheTest` 2/2（`findByUsername` 只查一次；`changePassword` 后重新加载并可见新 hash）+ `LlmHttpClientTest` 3/3（单例、HTTP/1.1 钉死、10s 连接超时）+ `AgentAccessServiceTest` 4/4（构造器新增依赖后无回归）+ `AnthropicChatModelBuilder*Test` 18/18 + `HttpTimeoutsTest` 6/6 + `ChatRunLeaseDbTest` 4/4（Spring 上下文注入 UserCache 正常），合计 41/41。

**偏差记录：**
- 未做任何缓存命中率/池等待的量化对比（无 P5 压测环境），本轮只消除结构性浪费；TTL/容量后续可按指标调整。
- 渠道适配器（飞书/钉钉/Slack 等）各自持有 `HttpClient`，未并入共享实例——它们的生命周期与重试/上传语义绑定，改动风险大于收益，不在本任务范围。
- 会话缓存按上条评估明确**不做**；若未来出现读多写少的会话查询热点，再单独设计。

**Files:**
- Create: `AuthUserCache.java`、`LlmHttpClient.java`
- Modify: `AuthService.java`（findByUsername 缓存 + 5 处失效）、`AgentAccessService.java`（scope 失效）、`OpenAiCompatibleChatModelBuilder.java`、`AnthropicChatModelBuilder.java`、`application.yml`（`aiworker.auth.user-cache.*`）

- [x] 会话/agent/技能热点缓存（Caffeine，TTL + 主动失效）→ 账号缓存已做；会话缓存评估后不做（每轮写）；技能/工作区沿用既有缓存。
- [x] Hikari 按压测结果调优（默认 30 不动，给出证据再改）→ 保持默认，监控已就绪，待 P5 数据。
- [x] 模型调用 HTTP 连接池复用。

---

## P5：压测与 SLO 闭环（持续）

**Status:** 工具、门槛与本地桩基线已完成，三项基线发现（连接级快速重试、冷启动预跑建图、SSE `Connection: close` 的 Node 网关 400 竞态）已实施并回归验证（2026-11-26）。本机可测部分已收口：200 并发 ×10 分钟达标；500 并发受「应用+桩+压测端同机自饱」限制，归档为环境受限（需真实 provider + 独立负载机）；飞书 20/50 QPS 待沙箱应用与可配置 `apiBaseUrl`。

- [x] **并发 SSE 场景：** 新增 `perf/sse-load.mjs`（零依赖 Node ≥20，真实走 `/api/v1/chat/stream`，解析 SSE）：`CONCURRENCY`/`DURATION_SEC`/`RAMP_MS`/`SLOW_RATIO`（默认 10% 慢客户端，按 chunk 人为延迟读取）；统计 TTFT（首个 `content_delta`/`thinking_delta`）、完成、HTTP/传输错误、超时断连的分位数，`--gate` 按 `TTFT_P95_MS`/`ERROR_RATE_MAX`/`DISCONNECT_RATE_MAX` 非零退出。已用本地 SSE 桩验证：3 并发全完成、p95/p99 正确、门槛失败退出码 2。
- [x] **指标：** 服务端补 `aiworker.chat.ttft`（Micrometer Timer，从 RunState 注册到首 token，`ChatStreamTracker.markFirstTokenReceived`）；断连/背压/准入指标已存在（`aiworker.sse.subscriber.dropped|evicted`、`aiworker.chat.rejected{reason}`、`aiworker.chat.queue.size`、`HikariPoolMonitor`）。
- [x] **回归门槛：** 200 并发 10 分钟的命令与 CI 步骤示例已写入 `perf/README.md`（含指标口径表、gate 默认值、数据隔离警告）。
- [x] **执行基线（本地桩）：** 用独立 H2 库 + 本地 OpenAI 兼容桩（首 token 30ms、40 个 delta、每 delta 20ms）跑通 1/5/10/50/100 并发（10% 慢客户端），记录如下（INFO 日志、放开门禁与 bulkhead、`say ok` 短 prompt）：

  | 并发 | 完成 | 墙钟 | TTFT p50 | TTFT p95 | TTFT p99 | 备注 |
  |---|---|---|---|---|---|---|
  | 1（冷） | 1/1 | 1s | 116ms | — | — | 图缓存已热 |
  | 1（进程刚起） | 1/1 | 3s | 1396ms | — | — | 冷 JIT + 首次建图 |
  | 5 | 5/5 | 2s | 525ms | 529ms | 529ms | 干净 |
  | 50（冷建图，修复前） | 50/50 | 22s | 4912ms | 6333ms | 6418ms | 50 个请求同撞 `computeIfAbsent` 建图单飞 |
  | 50（热，干净） | 50/50 | 22–23s | 306–685ms | 2.2–2.7s | 2.9–3.6s | 两次重复 |
  | 50（热，传输抖动） | 49/50 | 121s | 1140ms | 37s | 66s | 桩偶发重置连接 → 重试退避放大 |
  | 100（热） | 100/100 | 33s | 1361ms | 3.4s | 30s | p99 受单条重试流拖尾 |
  | 50（修复后，干净） | 50/50 | 21–25s | 752–1251ms | 2.6–2.9s | 3.6–4.4s | 进程日志降噪 + 建图预跑 |
  | 8（故障注入，35% 连接被杀） | 8/8 ×3 | 2–20s | 1945ms | 11.3s | 11.3s | 最坏单请求连续 7 次断连，重试等待 117→2320ms 封顶 ≈9s |
  | 200 ×10min（修复前） | 60,389 流 / 仅 31,296 成功 | 634s | 428ms | 2064ms | 5447ms | 48% 流 `done.status=error`（网关空 400），脚本 `completed` 口径掩盖 |
  | 200 ×10min（修复后） | 51,253 流 / 51,249 成功 | 634s | 141ms | 1209ms | 2291ms | 0 空 400、0 拒绝、0 断连；慢客户端（10%）p50 918ms / p95 2314ms |
  | 500 ×2.5min（修复后，单机自饱） | 1,642 流 / 708 成功（934 deadline） | 259s | 100ms | 117.6s | 118.6s | 非容量结论：应用+桩+压测端同机互相拖慢，详见 `perf/README.md`「已知限制」 |

  环境recipe：`target/*.jar --server.port=18088` + `--spring.datasource.url=jdbc:h2:file:./db/...` + `--logging.level.com.aiworker=INFO` + `AIWORKER_CHAT_MAX_CONCURRENT=700 AIWORKER_CHAT_MAX_PER_OWNER=700 AIWORKER_LLM_BULKHEAD_MAX_CONCURRENT=700`（单账号压测必须放宽 per-owner=4 与 per-provider=8，否则测的是准入拒绝）；provider 指向本地桩，模型走 `lmstudio` + `stub-model`。脚本新增 `HOLD_SEC` 持续模式（每个 worker 循环新会话直到时限），用于 10 分钟持续压测。
- [x] **基线发现并修复（P5 直接产出）：**
  - `OpenAiCompatibleChatModelBuilder.logOpenAiRequest` 每轮把**完整请求体**（system prompt + 全部工具 schema，数百 KB）以 INFO 写入同步文件 appender：dev profile 下同时进 `aiworker.log` + `aiworker-debug.log` + console，50 并发即出现 appender 锁排队拖慢整机，且把 prompt/工具定义泄漏进日志。已改为 `isDebugEnabled()` 守卫 + DEBUG。
  - 传输层错误（`header parser received no bytes` 等）被归为 `SERVER_ERROR`，按 3s/6s/12s/24s/48s 退避重试；一次连接抖动就把 TTFT 拉高 10–60s 并可能触发 120s 断连。**已修复（2026-11-26）：** 新增 `ErrorType.CONNECT_ERROR`（`Connection refused/reset`、`Broken pipe`、`PrematureClose`、`header parser received no bytes` 等连接建立阶段失败），走独立退避表 `{150, 300, 600, 1200, 2000}ms`（±30% jitter，封顶 2s），且不广播"限流等待"提示、不计入 provider 健康。故障注入验证（代理按 35% 概率在响应字节前断开 chat 连接）：重试等待实测 108–2320ms，最坏 7 连击请求 ~11s 完成；旧表同一链路需 >2min 必然断连。`ErrorClassificationTest` / `ErrorTypePolicyTest` / `LaneDPerformanceFixesTest` 覆盖分类与退避。
  - 冷启动首轮 TTFT ~1.4–4.9s：50 个首请求同时触发 `AgentService.getOrBuildAgent` 的 `computeIfAbsent` 单飞建图（含 `ToolRegistry.getEnabledToolSet` → I18n/SystemSetting DB 读 + 全容器 @Component 反射扫描）。热身后 p50 回到 0.3–1.4s。**已修复（2026-11-26）：** `AgentService` 在 `ApplicationReadyEvent` 后用虚拟线程预跑所有 enabled agent 的图（仅 servlet 容器；单 agent 失败不影响启动），构建的 key 与 Web 新会话一致（未 pin → `""`；已验证新会话 `modelProvider/modelName` 为 null）。启动日志 `[Prewarm] warmed 16 of 16 enabled agent graphs ... in ~9s`；预跑后立刻 8 并发压测，运行窗口内 `Building AgentToolSet` 计数为 0（无重复建图），冷启动 TTFT p50 2.0s（剩余成本为 JIT/类加载，不再是建图单飞）。显式 pin 模型的会话仍会各自建图一次（用户主动切换模型，低频）。
  - **SSE 强制 `Connection: close` 与 Node 网关的 400 竞态（已修复 2026-11-26）：** 200 并发 10 分钟跑出 `streams=60,389 completed=60,384`，但按 `done.status` 分组是 **31,296 completed / 29,088 error**——近一半流实际失败，服务端日志是 29,088 条 `status=400 BAD_REQUEST, body=`，与 stub 侧 `HPE_CLOSED_CONNECTION` 计数 1:1。定位：所有 LLM 请求都带 `Connection: close`（原意是每次新建连接，规避网关空闲关连接），JDK HttpClient 在该头存在时会写完请求就 `shutdownOutput`，Node/llhttp 网关把 FIN 当解析错误回一个空 400，与 SSE 响应竞速（60 并发稳定复现 ~50%；单请求不复现；把 provider `generateKwargs.headers.Connection` 覆盖成 `keep-alive` 后立即归零，确认因果）。修复：SSE 路径在 WebClient filter 剥离 `Connection`（`OpenAiCompatibleChatModelBuilder.stripConnectionHeaderFilter`；用户显式配置 `headers.Connection` 时不剥离），REST 同步调用仍保留 fresh-connection；复用连接的死 socket 由新增的 `CONNECT_ERROR` 亚秒重试兜底。修复后同参数 200 并发 10 分钟：51,249/51,253 成功、0 空 400、0 准入拒绝、0 断连，TTFT p50 141ms / p95 1.2s / p99 2.3s，`CONNECT_ERROR` 仅 5 次。**口径修正：`sse-load` 的 `completed` 只是"收到 done 事件"，判读必须同时看 `status` 分布**（已写入 `perf/README.md`）。
  - 本地 Windows + H2 文件库的墙钟噪声大（同配置 22s vs 121s），结论需多次重复取区间；真实 provider 的 200 并发 10 分钟仍需在有真实模型的独立库上跑。
  - **500 并发本地复测（4-worker `node:cluster` 桩）仍自饱，判为环境受限（2026-11-26）：** 1,642 流 / 708 成功 / 934 deadline，TTFT p50 100ms、p95 117.6s。桩侧 `served` 合计恰等于客户端流数且结束时 `active=0`（请求全部到达并回写完）；服务端 `perf_summary` n=1,589、p50 1.8s，长尾 p90≈120.1s 精确贴着客户端 120s deadline；运行末段（客户端停止发压后）p99 仅 2.4s；准入拒绝/HTTP/传输错误均为 0。结论：JVM + 桩 + Node 压测端三进程同机自饱，压测端事件循环跟不上，不能作为应用容量结论；500 并发须真实 provider + 独立负载机复测，本机不再调参。
- [ ] **执行基线（真实 provider）：** 200 并发 10 分钟 + 500 并发（需可用模型与独立库；本地桩无法覆盖真实首 token 与流控）。
- [ ] 飞书 20/50 QPS 端到端（需飞书沙箱应用；本轮仅给出 mock 端点方案）。
- [ ] 前端首屏与滚动帧率采集（浏览器侧，另立）。

**偏差记录：**
- 计划要求 k6，但本机无 k6，且原生 k6 不支持 SSE 流式读取（需 xk6-sse 自定义构建）。改用零依赖 Node 脚本，命令行参数与 k6 场景语义对齐；如后续 CI 强制 k6，可按 `perf/sse-load.mjs` 的口径移植。
- 服务端 TTFT 从「准入后注册」开始计时，不含并发排队等待；端到端排队影响由压测脚本的首 delta 时间体现，两者结合看。

**Files:**
- Create: `perf/sse-load.mjs`、`perf/README.md`
- Modify: `ChatStreamTracker.java`（TTFT timer + 测试钩子）、`perf/sse-load.mjs`（`HOLD_SEC` 持续模式）、`OpenAiCompatibleChatModelBuilder.java`（请求体日志降为 DEBUG；SSE 剥离 `Connection` 头的 filter）、`NodeStreamingChatHelper.java`（`CONNECT_ERROR` 分类 + 亚秒退避表）、`AgentService.java`（启动预跑建图）、`ErrorClassificationTest.java`/`ErrorTypePolicyTest.java`/`LaneDPerformanceFixesTest.java`/`StreamingConnectionHeaderTest.java`（分类/策略/P5 回归）

---

## Track B：Agent 团队 + IM（飞书）接入（待拍板，建议排在 P2 之后）

**现状：** `AgentTeamEntity`（lead + workspace + settings）、共享任务板（blockedBy / in_review / 交付物 / 时间线 / 子会话）与飞书流式卡片、审批卡都已存在。缺的是「团队在 IM 里可被寻址、进度可被投影、并发可被隔离」。

LoopForge 的「团队」本质是编码交付流水线；可借的是 **run lease / artifact 契约 / rejectTo**，不是团队概念本身。AIWorker 已有任务板，应复用而不是另建编排引擎。

| Gap | 方案 |
|---|---|
| 渠道不能绑定团队 | 新表 `aiworker_team_channel_binding`：team_id、channel_id、chat_id/group_id、触发前缀、notify_mode；一个群绑定一个 Team |
| 群里无法下达目标 | `/team <goal>`、绑定后 `@bot <goal>`、`/team status|approve|stop`；复用现有魔法命令与卡片 action |
| 进度刷屏 | 任务板事件投影为**单张聚合卡片**（任务/状态/assignee/blockedBy/交付物），500ms 节流；终态发结果 + Web 团队页深链 |
| 并发互相挤占 | Team run 使用独立准入桶 `team:<id>`；IM 路由队列从「按 channelType」改为「按 channelId」，每个飞书 bot 独立消费线程 |
| 组合不可复用 | Team Blueprint（JSON/YAML）：agents + roles + tools + SOP + 模型预设 + 渠道模板；导入即用、版本化 |
| 任务中断无契约 | 任务租约、`rejectTo` 驳回重派、artifact 交付契约（借 LoopForge） |
| 权限不清 | 群成员 ↔ 平台用户映射；谁能下目标、谁能审批；团队工具白名单；卡片操作全审计 |

**阶段：**
- **B1（1 周）** 渠道绑定 + `/team` 命令 + Lead 只读进度卡。
- **B2（1–2 周）** 任务板事件投影、审批卡、交付物下载、Web 深链。
- **B3（2 周）** Team Blueprint + 组合校验（角色/工具/模型/SOP 依赖检查）。
- **B4（1 周）** 并发隔离（team bucket + per-channel queue）+ 压测。
- **B5（可选）** 跨团队协作、团队模板市场。

**依赖：** 必须先完成 P2 的飞书发送队列与限流，否则团队聚合卡片的高频更新会直接打爆 429。

---

## KPI

| 指标 | 现状 | P1 后 | P4 后 |
|---|---|---|---|
| 单实例并发流 | 未压测 | 200 稳定 | 500 稳定 |
| 慢客户端影响 | 阻塞整会话 | 隔离 | 隔离 |
| 1000 消息首屏 | 全量渲染 | <1s | <1s |
| 飞书发送成功率 | 未统计 | >99% | >99.5% |
| token 刷新并发 | 无保护 | 单飞 | 单飞 |
| 双实例无粘性 | 否 | 否 | 是 |
| 重连重复事件 | 已按 body 去重 | 标准头去重 | 跨节点去重 |

---

## 风险与回退

- **广播改造**是最高风险项：先加开关 `aiworker.stream.subscriber-queue.enabled=false`，灰度开启；保留旧路径一个版本。
- **飞书发送队列**：审批卡走独立高优先级队列，避免与文本争抢。
- **分页接口**：先加可选参数，不破坏旧调用；前端切换前双跑一周。
- **事件落库**：delta 合并写，避免写放大；保留内存回放作为快路径。

---

## 执行方式

- Phase 0 在本轮直接实施；每完成一个 Task 跑单测 + 编译。
- Phase 1–5 开工前各自生成任务级 TDD 计划（writing-plans），再选择 subagent-driven 或 inline 执行。