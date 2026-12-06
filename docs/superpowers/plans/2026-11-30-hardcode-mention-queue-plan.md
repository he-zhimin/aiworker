# 计划 v2：去硬编码治理 + 飞书群仅 @ 唤醒 + 会话排队/新会话

> 日期：2026-11-30（v2 基于当前代码重新取证）
> 状态：待你拍板 §7 的 4 个决策后开工
> 范围：`aiworker-server` 渠道接入层、会话调度层；文档与测试；少量配置/UI
> 与 v1 的差异：v1 中「fail-closed、chat_type 归一、Webhook 别名匹配、Mailbox + 位次回执」**已经落地**；本版改为「核对现状 → 收口残余风险 → 补齐 QoderWake 式唤醒」。

---

## 0. 结论先行

| # | 你的诉求 | 当前真实状态（已核对） | 还差什么 |
|---|---|---|---|
| 1 | 场景类硬编码要彻底优化掉 | **主源码已干净**：`git grep -i <domain> src/main/java` 仅命中 Unix 命令 `srm`（`WorkspacePathGuard.java:525`）。全局 `ai-coding.<domain>.*`、`<domain>-context/` 已删除，已改为「业务域→代码项目档案」。 | 残余在**测试夹具、文档、示例数据、二进制截图**，以及**散落的可调常量**；缺自动化门禁去防回流 |
| 2 | 飞书群里不 @ 也会回消息 | 已有三道防线：`resolveIsGroup` 保守按群（`:1206`）、`mention_identity_policy=closed` 默认 fail-closed（`:1215`）、适配器闸门（`:1816-1844`）+ 共享闸门（`AbstractChannelAdapter.java:383-417`） | ① **按姓名匹配 + 别名学习**可能把「@同名的人」误判成 @bot 并学到缓存（`:1127`、`:1027-1090`）；② 存量渠道行若持久化了 `require_mention=false` 会静默放行；③ 缺一条「为什么回/为什么没回」的结构化日志与健康位；④ Router 层没有二级闸，未来新增入口可能绕过 |
| 3 | 类 Qwake（QoderWake）新会话避免阻塞 + 并发时告知前面还有多少条 | `ConversationMailbox` + 位次回执已存在（`ChannelMessageRouter.java:114-127,689-736,742-757`）；Web 侧 `ChatConcurrencyGuard` 已有 `QueueStatus(ahead,queueSize,estimatedWaitMs)` + SSE `queued` 事件（`ChatConcurrencyGuard.java:194-220,309`；`ChatController.java:2130-2144`） | ① 回执被 15s 节流，突发并发时**部分消息看不到自己的位次**；② 长任务占死渠道消费线程（每渠道 4 个），会话间会互相饿死；③ 只有手动 `/new`，没有「忙碌时一键唤醒新会话」策略；④ 话题群没有按话题隔离会话；⑤ 容量/节流等全是代码常量 |

---

## 1. 工作流 A：飞书群「仅 @ 唤醒」收口

### A0. 先诊断，不盲改（半天，零行为变化）

1. **结构化闸门日志**（INFO，一条消息一行）：
   `chatId / messageId / chatType / isGroup / requireMention / identityKnown / mentionMatched / matchSource(id|name|alias|dual) / decision / reason`
   - 落点：`FeishuChannelAdapter.handleFeishuMessage`（`:1784` 起）与 `processWebhookPayload`（`:1700`）。
   - 现有日志只区分 `identity_unknown / not_mentioned`，缺 `matchSource`，无法定位「为什么被当成 @ 了」。
2. **启动自检**：扫描 `aiworker_channel` 中 `channel_type='feishu'` 且 `config_json.require_mention=false` 的行，WARN 列出渠道名/ID（不改写）。
3. **健康位**：`/api/v1/channels` 返回体里新增 `mention_gate: ok|degraded|off`，degraded = bot 身份拉取失败。
4. **只读排障 SQL**写入 `docs/deploy/channel-troubleshooting.md`：
   `select id,name,enabled,config_json from aiworker_channel where channel_type='feishu';`
5. **真实复现矩阵**（测试群）：纯文本 / @bot / @某人 / 引用 bot 消息但不 @ / 话题群内回复。抓日志确认分支。

> 验收：能用一行日志解释任意一条「为什么回 / 为什么没回」。

### A1. 硬保证实现

1. **匹配优先级改为 ID-first，姓名只做兜底**（`FeishuChannelAdapter.java:1114-1160`）
   - `botOpenId` 已知时**只认** `open_id / union_id / user_id`，不再用 `name` 命中；
   - `botOpenId` 未知时允许 `name` 命中，但日志标记 `matchSource=name` 且**不写入别名缓存**。
2. **收紧别名学习**（`:1027-1090`）
   - 只有 `matchSource=id` 的单 mention 投递才 `learnFromTrack`；
   - 双重投递推断（`track.matched`）仅在同一 `sender_id` 且单 mention 时生效；
   - 学习项 TTL（现有 `evictStaleTracks`）再加一个容量上限（如每群 32 项），防污染扩散。
3. **发送者自过滤**（新增，渠道层）
   - `sender_type == "app"` 或 `senderOpenId == botOpenId` 的入站直接丢弃（审批卡合成消息除外，见下）。
   - 现在只有 trigger 侧有 `BotSelfFilter`，渠道主链路没有。
4. **Router 二级闸（防御纵深）**（`ChannelMessageRouter.processMessage` 开头）
   - 新增：`ChannelAdapter.requiresBotMention(channelEntity)`；为真且 `message.getBotMentioned() != TRUE` 且非私聊 → 丢弃 + WARN。
   - 合成消息（`ToolGuardCardHandler.buildSynthetic`，`:157`）显式 `botMentioned(true)`，避免被二级闸误杀。
5. **存量配置治理**
   - UI 保持默认 true（`channelConfigJson.ts:23,60`）；
   - 启动审计（A0-2）持续告警；提供一次性迁移脚本把显式 false 改回 true（**需人工确认后执行**，不做自动改写）。
6. **唤醒口径（按你的原话取最严）**
   - 唯一唤醒条件：mentions 命中 bot；
   - `@bot + 引用` 时引用内容仅作上下文（现有 `enable_quoted_context`）；
   - 单独引用/回复 bot 消息**不唤醒**；`@所有人` 不算；
   - 预留 `wake_on_quote_to_bot`（默认 false，本期只登记不实现）。

### A2. 测试与验收

- 单测（扩 `FeishuMentionTest` / `FeishuMentionNamesTest` + 新增 `ChannelMentionGateTest`）：
  - `botOpenId` 已知、mention 只带同名姓名（非 bot）→ **不命中**；
  - `botOpenId` 未知、mention 带 name → 命中但**不学习**；
  - 单 mention 是真人、name 恰与 bot 同名 → 不命中、不学习；
  - 群消息 `botMentioned=null` 走 Router 二级闸 → 丢弃；
  - `sender_type=app` → 丢弃；
  - 审批合成消息 → 正常放行；
  - `require_mention=false` → 显式放行（配置优先）。
- 冒烟：A0-5 矩阵，期望只有「@bot」有回复；日志可逐条解释。
- 回滚：`mention_identity_policy=open` + `require_mention=false` 可恢复旧行为。

---

## 2. 工作流 B：排队可见 + QoderWake 式「唤醒」

### B1. 现状与缺口

已具备：
- 每会话一个 `ConversationMailbox`（FIFO + 串行），入队返回 `ahead`（`ChannelMessageRouter.java:291-346`）；
- 会话忙碌回执「前面还有 N 条（含正在处理的 1 条）」（`:742-757`）；
- 队列满/拒绝策略（`busy_policy=queue|reject`）；
- `/new` 轮代 + 旧会话回执（`:1286-1300`、`ChannelMagicCommand.java:74`）；
- Web 侧排队位次 SSE 事件。

缺口：
1. 位次回执**按会话 15s 节流**（`:135,742-757`）：突发 3 条只有 1 条看得到位次。
2. 消费线程 = 渠道级固定 4 个（`:646`），一个 10 分钟任务会长期占用 1/4 通道容量。
3. 无「忙碌时自动/一键开新会话立即执行」。
4. 话题群（`chat_mode=topic`）所有话题共用同一会话，天然互相阻塞。
5. 容量、节流、最大并发全是 `@Value` 常量，运维不可调。

### B2. 回执语义：每条并发消息都可见

- 新增渠道配置 `ack_mode`：
  - `per-message`（**默认**）：每条入队消息都回一次，但**以引用回复该消息**的形式发出，内容带本条自己的 `ahead`，避免刷屏；
  - `throttled`：保留现 15s 节流（兼容旧行为）。
- 文案统一为两段：`已收到，前面还有 N 条（含正在处理的 1 条）` + `/wake 可立即开新会话`。
- 队列满文案保持可操作（现有已达标）。

### B3. 调度结构：会话串行，但会话之间不互相饿死

目标结构：

```
消息入站 → 渠道去抖队列（只做合并/去重）
        → ConversationMailbox.submit()  // 同步入队，返回 ahead
        → 会话 Worker（虚拟线程，每会话最多 1 个在跑）
             ├─ 全局 Semaphore(max-active-turns，默认 32)
             └─ 完成后自己 drain 下一条
```

- 删除/降级 `consumeLoop` + `CONSUMERS_PER_CHANNEL`（`:646-678`）为兼容开关（默认关）；
- 每会话严格串行由结构保证，不再有线程阻塞在会话锁；
- `pendingCount() = 队列长度 + (RUNNING ? 1 : 0)`，位次语义不变；
- `mailboxes` 空闲 30 分钟回收，防内存泄漏；
- 关闭时 `drain()` 现有逻辑保留。

### B4. QoderWake 式唤醒

1. **`/wake`（新命令，别名 `/新会话`）**
   - 语义：轮代后**本条消息立即入新会话队首执行**，不取消旧会话；
   - 与 `/new` 的区别：`/new` 只换会话（下一条才生效），`/wake <文本>` 换会话并立刻执行 `<文本>`。
2. **引用 + @ 回到原会话**（`quote_routing`，默认开，见 §7.1）
   - 消息同时「有 `parent_id`」且「@bot」→ 查 `QuoteIndex` 强制投递到被引用消息所属会话；
   - 该会话忙碌时按 `queue` 排队，并回执「已接续原会话，前面还有 N 条」；
   - 查不到映射才回落当前活跃会话并记 `quote_route=miss`。
3. **纯 @ 自动新会话**（`wake_on_mention`，默认 false）
   - 开启后：群内「@bot 且无引用」的消息自动 `rotate()` 后立即执行，最接近 QoderWake Wake-up Mode；
   - 关闭时（默认）：沿用「排队 + 每条位次」，用户可用 `/wake` 手动新开。
4. **`busy_policy=fork`（可选，默认关）**
   - 检测到当前会话忙碌时自动轮代，本条进新会话立即执行；
   - 回执明示：`已为你新开会话 ~N；旧会话仍有 M 条在执行，不会被打断`；
   - 上下文不连续，风险已知，故默认关。
5. **话题群按话题独立会话**（飞书 `chat_mode=topic`）
   - 会话 key 从 `{chatId}` 改为 `{chatId}:{threadId|rootId}`（事件里取 `thread_id`/`root_id`，缺失则回落现状）；
   - 效果：同一群的不同话题天然并行，最接近 QoderWake 的「每任务一会话」。
6. **`/status` 增强**：当前代际、`ahead`、运行状态、旧会话积压。

### B5. Web 端对齐

- `ChatController` 503 分支（`:628-634`）从固定文案改为带 `ahead / queueSize / estimatedWaitMs / retryAfterMs`；
- `WebChatController` / `TalkModeWebSocketHandler` 同样透出位次；
- 前端排队提示直接消费已有 `queued` 事件字段（`:2130-2144`）。

### B6. 配置与运维

| 配置 | 默认 | 说明 |
|---|---|---|
| `aiworker.channel.mailbox.capacity` | 20 | 每会话队列上限 |
| `aiworker.channel.mailbox.max-active-turns` | 32 | 全局同时执行会话数 |
| `aiworker.channel.mailbox.idle-evict-minutes` | 30 | 空闲回收 |
| `aiworker.channel.mailbox.busy-ack-min-interval-ms` | 15000 | 仅 `throttled` 模式生效 |
| `aiworker.channel.debounce-ms` | 当前值 | 现为常量，收进配置 |
| 渠道 JSON `busy_policy` | `queue` | queue / reject / fork |
| 渠道 JSON `ack_mode` | `per-message` | per-message / throttled |
| 渠道 JSON `quote_routing` | `true` | 引用+@ 回到被引用消息所属会话 |
| 渠道 JSON `wake_on_mention` | `false` | 开：纯 @（无引用）自动新开会话 |
| 渠道 JSON `require_mention` | `true` | 保持 |
| 渠道 JSON `mention_identity_policy` | `closed` | 保持 |

UI：`ChannelEditModal.vue` 已有 `require_mention`；补 `busy_policy`、`ack_mode` 两项。

### B7. 测试与验收

- 并发单测：同会话 5 条并发 → 顺序执行、位次 1..5 且**每条都有回执**；不同会话并行，总耗时 ≈ 单条；
- 防抖：窗口内 2 条合并后位次按合并计；
- `/wake`：旧会话继续跑、新会话立即执行、上下文隔离；
- 引用 + @：投递到被引用消息所属会话（即使当前已轮代）；引用未命中 → 回落活跃会话并记 miss；
- `wake_on_mention=true`：纯 @ 自动新开；`false`（默认）：进入当前会话排队；
- `fork` 策略：忙碌自动新会话，回执含旧会话积压数；
- 话题群：两个话题互不阻塞；
- 全局上限：超过 `max-active-turns` 时排队而非线程膨胀；
- 空闲回收：30 分钟后 mailbox 被清除，再次入站自动重建；
- 冒烟：发一条 2 分钟任务，再连发 3 条，观察回执 N=1/2/3、最终顺序正确。

---

## 3. 工作流 C：去硬编码（全仓审计 + 门禁）

### C1. 当前盘点（已用 `git ls-files` + grep 取证）

| 级别 | 类别 | 位置 | 处置 |
|---|---|---|---|
| P0 | 文档含内网环境事实 | `docs/examples/demo-workspace-memory/*`（AGENTS/PROFILE/MEMORY/SOUL/README）、`docs/demo-domain-validation.md` | 改中性示例（`demo-domain`、`/path/to/repo`、`203.0.113.x`），或移到部署侧私有仓库 |
| P0 | 历史方案文档 | `docs/AI-Coding-*.md`（5 篇）、`docs/bug-团队子会话跨工作区归属错误.md` | 保留结论，脱敏环境事实；标题去场景化 |
| P1 | 测试夹具 | `BusinessDomainServiceTest`（`/path/to/repo`、`http://git.example.com/...`）、`CodeProjectServiceTest`、`ChannelMessageRouterGroupAttributionTest`（`@demo助手`）、`FeishuMentionNamesTest` | 统一改为 `demo` / `ou_bot_demo`；避免测试成为「硬编码合法区」 |
| P1 | 可调常量写死 | `BuildTool.java:45`（600s）、`ChannelMessageRouter.java:131,135,142`、`ChannelConversationRotation.java:53`（12h） | 收进配置（B6 已覆盖渠道侧） |
| P2 | 二进制截图含产品名 | `assets/images/preview.png`、`docs/images/article/*` | 重新截图或裁掉敏感信息 |
| 保留 | 官方平台域名 | `open.feishu.cn`、`api.dingtalk.com`、`ilinkai.weixin.qq.com` 等 | 平台事实，不属场景硬编码 |
| 保留 | `srm` 命令 | `WorkspacePathGuard.java:525,597` | Unix `srm` = secure rm，误报 |
| 保留 | 演示/种子数据 | `db/data-*.sql`、`application.yml:154-162` 业务域员工清单 | 已是配置/演示边界 |

> 结论：**主源码已无场景硬编码**；用户观察到的「还有很多」主要来自文档、示例与测试。本工作流重点是「把残余清掉 + 用门禁锁死」。

### C2. 处置动作

1. 文档脱敏：`docs/examples/demo-workspace-memory` 重命名为 `docs/examples/demo-workspace-memory`，内容替换为通用供应商/订单示例；
2. 测试去场景化：保留断言逻辑，只换名字与路径为 `demo`；
3. `docs/deploy/scenario-config.md` 保留为迁移说明，但删除内网地址与真实仓库名；
4. 常量可配（与 B6 合并交付）；
5. 对确有内网事实的历史文档，走 `git rm` + 归档到部署侧（**需你确认**）。

### C3. 防回归门禁（CI 必跑）

1. 扩 `NoScenarioHardcodeTest`（现仅扫 `src/main/java`，`:37`）：
   - 扫描范围扩到 `src/main/resources`、`docs/`、`aiworker-ui/src`、脚本；
   - 禁止 token（示例）：`ai-coding.<domain>`、`AI_CODING_<DOMAIN>`、`<project>`、`203.0.113.10`、`/path/to/codes`、`/path/to/repos`；
   - 白名单：`NoScenarioHardcodeTest` 自身、`docs/deploy/scenario-config.md`（迁移对照表）、`WorkspacePathGuard`。
2. 新增 `ConfigHygieneTest`：扫描被跟踪的文本文件中的 RFC1918 私网地址与盘符绝对路径，允许 `127.0.0.1`、`192.168.100.0/24`（文档示例）、`203.0.113.0/24`；失败信息给「文件:行 + 修复建议」。
3. 新增 `ToolShellSafetyTest`：工具层禁止 `ProcessBuilder("cmd.exe"` / `"sh"` 拼接外部输入（`ShellExecuteTool` 的平台适配列入白名单）。
4. 门禁结果接入现有 Maven 测试门禁。

### C4. DoD

- `git grep -i "ai-coding.<domain>\|AI_CODING_<DOMAIN>\|<project>"` 为 0；
- 文档/示例/测试中的内网 IP、真实盘符、真实仓库名为 0（白名单除外）；
- 两个不同构建系统的假项目验证 `build_check` / `git_ops` 不依赖 Maven/JDK8/GitLab；
- `mvn test` + `tsc` + `vite build` 全绿。

---

## 4. 交付批次

| 批次 | 内容 | 风险 | 依赖 |
|---|---|---|---|
| **B1** | A0 诊断日志 + A1 匹配收口 + Router 二级闸 + 配置审计/健康位 | 低（影响飞书群） | 无 |
| **B2** | B2 回执语义 + B3 调度结构 + B6 配置 | 中（顺序/去重必须回归） | B1 无强依赖，可并行 |
| **B3** | B4 `/wake` + `fork` + 话题群隔离 + `/status` + B5 Web 位次 | 中（会话语义变化） | B2 |
| **B4** | C1/C2 文档与测试去场景化 + C3 门禁 | 低 | 无，可最先做 |

> 建议顺序：B1 →（并行 C）→ B2 → B3。C 可独立先合，冲突面最小。

---

## 5. 总验收

1. 测试群纯文本 24h 零回复；@bot 100% 回复；每条丢弃都有 reason 日志；
2. 同会话并发按序执行，**每条**都收到「前面还有 N 条」；`/wake` 后新会话立即开始、旧会话不中断；
3. 主源码与文档 `grep` 场景 token 为 0；门禁测试在 CI 生效；
4. `mvn test`（JAVA_HOME=JDK21）+ `pnpm build` 全绿。

---

## 6. 风险与对策

| 风险 | 对策 |
|---|---|
| fail-closed 后应用缺 `im:message` 权限，群里彻底静默 | 健康位 `mention_gate: degraded` + 启动 WARN + 私聊可用 + 一条配置切回 open |
| per-message 回执刷屏 | 用「引用回复该消息」承载，不发独立消息；仍提供 `throttled` 模式 |
| 虚拟线程调度改动引入乱序/重复 | 去重 claim 保持在最前；补并发顺序测试；保留旧队列开关一版 |
| `fork` 导致上下文断裂 | 默认关；回执明示；`/new` 可回看旧会话 |
| 话题群 key 变化导致存量会话「消失」 | 仅在能取到 `thread_id/root_id` 时启用；旧会话按 chatId 别名回退读取（参考现有 `resolveGroupSessionSuffix` 别名回退） |
| 文档删除/改名影响外部引用 | 先 `git mv` 保留历史，README 加跳转说明；删除内网事实需你确认 |

---

## 7. 已拍板的决策（2026-11-30）

| 决策 | 结论 | 落地含义 |
|---|---|---|
| 忙碌默认策略 | **排队 + 每条位次** | `busy_policy=queue`、`ack_mode=per-message`；`fork` 仅作为可选配置，默认关 |
| 引用 + @ | **必须回到「被引用消息所属的会话」执行** | 新增 `quote_routing`（默认开）：按 `parent_id` 反查会话；查不到才回落当前活跃会话 |
| 仅有 @ | **原则上可以新开会话** | 提供 `/wake` 手动立即新开；渠道配置 `wake_on_mention=true` 可让「纯 @（无引用）」自动新开，默认 false，保持「排队+位次」 |
| 飞书身份未知 | **closed：丢弃群消息并告警** | 维持现状 + 健康位 `mention_gate: degraded` |
| 去硬编码范围 | **代码 + 测试 + 文档** | 连 `docs/examples/demo-workspace-memory`、AI-Coding 文档一起脱敏改名；门禁扩到文档与资源 |
| 话题群 | **启用「每话题独立会话」** | 会话 key 加 `thread_id`；取不到时回落现状 |

### 7.1 「引用 + @」路由的实现约束

`aiworker_message` 目前**没有**平台消息 ID 列，无法直接反查。方案：

1. `ChannelMessageRouter` 内新增 `QuoteIndex`：`platformMessageId → conversationId` 的有界 LRU（容量 10k，TTL 24h），入站处理与出站回复时写入；
2. Feishu 事件带 `parent_id` 时查 `QuoteIndex`：
   - 命中 → 强制投递到该 `conversationId` 的 mailbox（忙碌则排队并回报位次）；
   - 未命中 → 回落当前活跃会话，并在日志标记 `quote_route=miss`；
3. 若后续要求跨重启可靠，再给 `aiworker_message` 加 `external_message_id` 列（三库 Flyway），本期不做。

> 注意：这与「仅 @ 才唤醒」不冲突——引用但没 @ 的消息仍在 A1 闸门处被丢弃，不会进入路由。

---

## 8. 执行进度（2026-11-30）

### 已完成：B1（飞书收口）

| 项 | 落点 | 说明 |
|---|---|---|
| 命中来源分级 | `FeishuChannelAdapter.MentionMatch` / `matchEventMentions` | ID 优先；姓名兜底仅单 mention |
| 禁止姓名污染别名 | `collectMentionIdentifiers` 只收 ID；NAME 命中不学习、不置 matched | 修复「@同名真人后永久误唤醒」 |
| 自身消息回环过滤 | WS + Webhook 入口 | `senderOpenId == botOpenId` 直接丢弃 |
| Router 二级闸 | `ChannelAdapter.requiresBotMention` + `ChannelMessageRouter.processMessage` | 防御纵深；审批合成消息显式 `botMentioned(true)` |
| 闸门单行日志 | `mention gate DROP/ALLOW` 含 `matchSource` | 可解释每条消息去留 |
| 启动审计 | `ChannelMentionConfigAuditor` | WARN 列出 `require_mention=false` 的飞书渠道 |
| 健康位 | `GET /api/v1/channels/{id}/mention-gate` | `ok / degraded / off / inactive` |
| 单测 | `FeishuMentionTest` 新增 4 例 | 多 mention 姓名不命中、姓名不学习、webhook 同名守卫 |

### 已完成：C（去硬编码）

| 项 | 落点 |
|---|---|
| 示例脱敏 | `docs/examples/demo-workspace-memory/*`（示例域→Demo，去掉 `/path/to/repos`、真实仓库名） |
| 验证记录脱敏 | `docs/demo-domain-validation.md` → `docs/demo-domain-validation.md`，仓库名/ID 占位化 |
| AI-Coding 文档脱敏 | 5 篇文档中的仓库名、模块前缀、workspaceId 占位化 |
| 测试去场景化 | `BusinessDomainServiceTest` / `CodeProjectServiceTest` / `ChannelMessageRouterGroupAttributionTest` / `FeishuMentionNamesTest` |
| 门禁扩展 | `NoScenarioHardcodeTest` 扫描扩到 resources/docs/ui/scripts/根部署文件 |
| 既有门禁 | `ConfigHygieneTest`（私网 IP / 盘符）、`ToolShellSafetyTest` 继续生效 |

### 已完成：B2（排队可见 + 虚拟线程调度）

| 项 | 落点 | 说明 |
|---|---|---|
| 每条位次回执 | `ChannelMessageRouter.dispatchToMailbox` | `ack_mode=per-message`（默认）每条都回执；`throttled` 保留旧节流 |
| 虚拟线程 drain | `startDrain` / `drainMailbox` | 每会话一个虚拟线程按序执行，渠道 consumer 立即归还 |
| 全局并发上限 | `aiworker.channel.max-active-turns`（默认 32）+ `Semaphore` | 防止同时开太多 agent 轮次 |
| 配置化 | `aiworker.channel.mailbox-capacity` / `busy-ack-min-interval-ms` / `consumers-per-channel` | 均为既有 `@Value`，已确认可配 |

### 已完成：B3（/wake、引用+@、话题群）

| 项 | 落点 | 说明 |
|---|---|---|
| `/wake <文本>` | `ChannelMagicCommand` + `ChannelMessageRouter` | 轮代后立即执行文本；旧会话继续；`/唤醒` 别名 |
| 引用 + @ 回原会话 | `ChannelMessage.replyToMessageId` + `QuoteIndex` + `resolveInboundConversation` | 按 `parent_id` 反查会话；miss 回落活跃会话并记日志 |
| 纯 @ 可新开会话 | 渠道配置 `wake_on_mention`（默认 false） | 开启后群内纯 @ 自动轮代立即执行 |
| 话题群隔离 | `ChannelMessage.threadId` + `~t<hash>` 会话后缀 | WS 取 `thread_id`，Webhook 取 `thread_id`；缺失回落现状 |
| `/status` | `buildStatusReply` | 增加排队条数与 `/wake` 提示 |

### 已知暂缓

- mailbox 空闲回收（30 分钟）未实现：涉及与并发 submit 的竞态，先保持与旧实现一致。
- Web 503 响应的 `position/queueSize` 字段未加：SSE 侧已有 `queued` 事件。