# AIWorker 压测手册（P5）

目标：把「Web SSE 高并发 + 飞书渠道」的容量结论变成可重复的命令，而不是一次性手工观测。

## 1. 前置条件

- 已启动的 `aiworker-server`（`./run_backend.sh` 或 `mvn -pl aiworker-server spring-boot:run`）。
- 至少一个可用 Agent 与已配置的 chat 模型（真实 provider 会产生 token 费用）。
- 压测账号可登录，且能访问该 Agent。
- Node ≥ 20（脚本零依赖，用内置 fetch）。

> 不要在生产库上跑 500 并发。建议单独库 + 单独 provider key，或把 prompt 压到最短
> （默认 `只回复 ok`）并调低模型 `maxTokens`。

### 容量测试的环境要求

1. **日志级别用 INFO**：dev profile 默认 `com.aiworker=DEBUG`，且 `logback-spring.xml`
   的 `FILE_ALL` / `FILE_DEBUG` 是同步 RollingFileAppender。DEBUG 下的 SQL 日志 + 每轮
   大对象日志会把 50 并发全部堵在 appender 锁上（曾观测到 50 条流全部 120s 超时、零事件）。
   跑容量测试时加 `--logging.level.com.aiworker=INFO`。
2. **单账号压测必须放开门禁**：默认 `aiworker.chat.concurrency.max-per-owner=4`、
   `aiworker.llm.bulkhead.max-concurrent-per-provider=8`，单账号 50 并发测到的是准入拒绝
   而不是容量。容量场景用环境变量放宽：
   `AIWORKER_CHAT_MAX_CONCURRENT=700 AIWORKER_CHAT_MAX_PER_OWNER=700 AIWORKER_LLM_BULKHEAD_MAX_CONCURRENT=700`。
   准入/背压本身的正确性由单测覆盖，不要用压测结果反推。
3. **先热身再计基线**：冷进程的首次请求含 JIT 与类加载（观测 1.4–4.9s/次）。启动后
   `AgentService` 会用虚拟线程预跑建图（日志 `[Prewarm] warmed N of M enabled agent graphs`），
   建图不再是首并发冲击的瓶颈；但仍建议先发 1–2 个单流请求让 JIT 走到热路径再计。
4. **重复跑取区间**：本地 Windows + H2 文件库墙钟噪声大（同配置 22s vs 121s），至少跑
   2–3 次，报告 p50/p95 区间而不是单次数字。

## 2. Web SSE 压测

脚本：[`perf/sse-load.mjs`](./sse-load.mjs)。每个 worker 建独立会话、真实走
`POST /api/v1/chat/stream`，解析 SSE 事件，统计 TTFT / 完成 / 断连 / 错误分位。

```bash
# 50 并发基线
CONCURRENCY=50 DURATION_SEC=300 \
BASE_URL=http://localhost:8080 USERNAME=admin PASSWORD=*** AGENT_ID=1 \
node perf/sse-load.mjs --gate

# 200 并发（发版回归门槛场景）
CONCURRENCY=200 RAMP_MS=50 DURATION_SEC=600 \
BASE_URL=http://localhost:8080 USERNAME=admin PASSWORD=*** AGENT_ID=1 \
OUTPUT=perf/out/200.json node perf/sse-load.mjs --gate

# 500 并发（含 10% 慢客户端，默认 slowRatio=0.1）
CONCURRENCY=500 RAMP_MS=20 DURATION_SEC=600 SLOW_RATIO=0.1 SLOW_DELAY_MS=150 \
BASE_URL=http://localhost:8080 USERNAME=admin PASSWORD=*** AGENT_ID=1 \
OUTPUT=perf/out/500.json node perf/sse-load.mjs --gate

# 200 并发持续 10 分钟：每个 worker 在新会话上循环，直到 HOLD_SEC 到期
CONCURRENCY=200 RAMP_MS=20 HOLD_SEC=600 DURATION_SEC=300 \
BASE_URL=http://localhost:8080 USERNAME=admin PASSWORD=*** AGENT_ID=1 \
OUTPUT=perf/out/200-hold.json node perf/sse-load.mjs --gate
```

`DURATION_SEC` 是**单条流**的截止时间（超时计为断连），`HOLD_SEC` 是**持续模式**：
每个 worker 完成一条流后立刻用新会话 ID 开下一条，直到累计 `HOLD_SEC` 秒。不设
`HOLD_SEC`（默认 0）时每个 worker 只跑一条流（突发模式）。

完整环境变量见脚本头注释（`TTFT_P95_MS`、`ERROR_RATE_MAX`、`DISCONNECT_RATE_MAX`、
`MESSAGE`、`THINKING_LEVEL`、`OUTPUT` 等）。

### 本地桩基线（2026-11-26，仅供参考口径）

环境：独立 H2 文件库 + 本地 OpenAI 兼容桩（首 token 30ms、40 个 delta、每 delta 20ms），
INFO 日志、放开门禁与 bulkhead、`say ok`。

| 并发 | 完成 | 墙钟 | TTFT p50 | p95 | p99 |
|---|---|---|---|---|---|
| 5 | 5/5 | 2s | 525ms | 529ms | 529ms |
| 50（热，干净） | 50/50 | 22–23s | 306–685ms | 2.2–2.7s | 2.9–3.6s |
| 50（热，传输抖动，修复前） | 49/50 | 121s | 1140ms | 37s | 66s |
| 100（热） | 100/100 | 33s | 1361ms | 3.4s | 30s |
| 50（修复后，干净） | 50/50 | 21–25s | 752–1251ms | 2.6–2.9s | 3.6–4.4s |
| 8（故障注入，35% 连接被杀） | 8/8 ×3 | 2–20s | 1945ms | 11.3s | 11.3s |
| 200 ×10min（修复前，`Connection: close` 竞态） | 60,389 流 / 仅 31,296 成功 | 634s | 428ms | 2064ms | 5447ms |
| 200 ×10min（修复后，`HOLD_SEC=600`） | 51,253 流 / 51,249 成功 | 634s | 141ms | 1209ms | 2291ms |
| 500 ×2.5min（修复后，单机自饱） | 1,642 流 / 708 成功（934 deadline） | 259s | 100ms | 117.6s | 118.6s |

200×10min 修复后那行的补充：`errorRate=0.0001`（4 条 client-side `fetch failed`）、
`disconnectRate=0`、服务端空 400 = 0、准入拒绝 = 0；10% 慢客户端 TTFT p50 918ms /
p95 2314ms；`CONNECT_ERROR` 仅 5 次（全部亚秒重试成功）。修复前同参数那行的 48%
失败流就是下文"空 400"条目描述的 `Connection: close` 竞态。

500 ×2.5min 那行不是容量结论：应用、LLM 桩、压测客户端挤在同一台 18 核机器上，
500 并发下三者互相拖慢。要按「已知限制」中"500 并发需真机分离"那条判读。

修复后三处变化（2026-11-26）：

- **连接级失败走亚秒重试**：`CONNECT_ERROR`（`header parser received no bytes`、
  `Connection refused/reset`、`Broken pipe`、`PrematureClose` 等）单独归类，退避表
  `{150, 300, 600, 1200, 2000}ms`（±30% jitter，封顶 2s），不再套 3s/6s/12s/24s/48s
  的 5xx 表。故障注入跑（本地代理按 35% 概率在响应字节前断开 chat 连接）实测重试等待
  108–2320ms；最坏一条请求连续 7 次断连，总等待 ≈9s、11.3s 内完成（旧表同一链路 >2min
  必然触发 `DURATION_SEC` 断连）。连接级重试不广播"限流等待"提示，也不计 provider 健康。
- **启动预跑建图**：`AgentService` 在 `ApplicationReadyEvent` 后用虚拟线程预构建全部
  enabled agent 的图，启动日志出现
  `[Prewarm] warmed N of M enabled agent graphs (K skipped) in Xms`。构建 key 与 Web
  新会话一致（未 pin → 空 key）。预跑后立刻压测，运行窗口内 `Building AgentToolSet`
  为 0；冷启动剩下的 1–2s 是 JIT/类加载，不再是建图单飞。
  显式 pin 模型的会话会各自建图一次（用户主动切换，低频）。
- **SSE 不再带 `Connection: close`**（Node 网关 400 竞态）：此前所有 LLM 请求都强制
  `Connection: close` 以保证每次新建连接；JDK HttpClient 在该头存在时会在写完请求后
  立即 `shutdownOutput`，Node/llhttp 系网关（大量 OpenAI 兼容网关是 Node 写的）把这次
  FIN 当成解析错误，回一个空 body 的 `400 Bad Request`，与 SSE 响应竞速。实测 60 并发
  下约一半流的 `done.status=error`（stub 侧同一窗口 `clientError` 计数与 error 流数
  1:1），且换并发/换机器仍在；把 `generateKwargs.headers.Connection` 覆盖成
  `keep-alive` 后立刻降为 0，确认因果。修复方式：SSE 路径在 WebClient filter 里剥离
  `Connection`（`OpenAiCompatibleChatModelBuilder.stripConnectionHeaderFilter`，用户显式
  配置 `headers.Connection` 时不剥离），REST 同步调用仍保留 fresh-connection；复用连接
  产生的死 socket 由 `CONNECT_ERROR` 亚秒重试兜底（修复后 60 并发 20s 窗口只出现 1 次
  `ECONNRESET`，全部重试成功，clientError 计数不再增长）。

这些数字只代表「应用层 + 本地 H2」的容量下限，不含真实模型首 token 与云端流控；
真实 provider 的 200×10min 门槛仍需单独跑。

输出：控制台汇总 + 可选 JSON（`OUTPUT`）。

### 指标口径

| 指标 | 来源 | 说明 |
|---|---|---|
| TTFT P50/P95/P99 | 压测脚本（首个 `content_delta`/`thinking_delta` − 请求发出） | 端到端口径，含准入排队 |
| 服务端 TTFT | `aiworker.chat.ttft`（Micrometer Timer） | 从 `RunState` 注册（准入后）到首 token |
| 断连率 | 脚本 `deadline` / 总流数 | 超过 `DURATION_SEC` 仍未收到 `done` |
| 广播丢弃/驱逐 | `aiworker.sse.subscriber.dropped/evicted` | 慢客户端背压的直接证据 |
| 准入拒绝 | `aiworker.chat.rejected{reason=...}`、`aiworker.chat.queue.size` | 排队/拒绝是否符合预期 |
| 连接池压力 | `HikariPoolMonitor` 日志（30s 打点） | `active>80% 且 waiting>0` 告警 |

指标端点：`/actuator/metrics/aiworker.chat.ttft`、`/actuator/prometheus`（如已启用）。

### 结果判读：`status` 分布

脚本汇总里的 `completed` 只表示"收到了 `done` 事件"，**不代表会话成功**——`done.status`
为 `error` 的流同样计入。改动前后必须单独统计状态分布：

```bash
node -e "const d=require('./perf/out/200.json');const s={};for(const r of d.results)s[r.status]=(s[r.status]||0)+1;console.log(s)"
```

修复前的 200 并发 10 分钟跑曾出现 `streams=60,389 completed=60,384`，但状态分布是
`completed 31,296 / error 29,088`（48% 的流实际失败，全部是网关空 400）。只看脚本汇总会
把失败当成成功；TTFT 分位不受影响（error 流没有 content_delta，不进 TTFT 样本）。

### 回归门槛（默认值，可在 env 覆盖）

| 门槛 | 默认 |
|---|---|
| `TTFT_P95_MS` | 5000 |
| `ERROR_RATE_MAX` | 0.01 |
| `DISCONNECT_RATE_MAX` | 0.02 |

`--gate` 任一不满足即退出码 2，可直接作为 CI 步骤：

```yaml
- name: SSE 200-concurrency gate
  env:
    BASE_URL: ${{ secrets.PERF_BASE_URL }}
    TOKEN: ${{ secrets.PERF_TOKEN }}
    AGENT_ID: ${{ vars.PERF_AGENT_ID }}
    CONCURRENCY: "200"
    DURATION_SEC: "600"
  run: node perf/sse-load.mjs --gate
```

## 3. 飞书渠道

飞书侧的限流/重试已在服务内（发送队列 + 429 退避）覆盖；端到端 QPS 压测需要
飞书沙箱应用与真实 webhook，**本轮未做**。可用的替代做法：

1. 用 mock Feishu HTTP 端点（本地 stub）承接 `/open-apis/im/v1/messages`，验证
   发送队列在 20/50 QPS 下不丢消息、重试次数符合预期；
2. 用真实应用跑单群低速率（≤5 QPS）冒烟，观察 `aiworker.feishu.*` 指标与日志。

### 20/50 QPS 的本地实施方案（尚未实施）

阻塞点：`FeishuChannelAdapter.getApiBaseUrl()` 按 `domain` 硬编码
`https://open.feishu.cn` / `https://open.larksuite.com`，没有配置覆盖入口；`ChannelController`
也没有"测试发送"端点。要做端到端 QPS 压测需要：

1. **产品改动（小）**：`getApiBaseUrl()` 支持 `configJson.apiBaseUrl` 覆盖（默认行为不变），
   用于指向本地 mock；再提供一个仅 admin 可用的批量发送入口，或直接向
   `/api/v1/webhooks/feishu` 灌入站事件，驱动 收 → Agent → 出站队列 全链路。
2. **Mock Feishu**：`POST /open-apis/auth/v3/tenant_access_token/internal`（返回 token）、
   `POST /open-apis/im/v1/messages`（可注入 429/5xx 验证退避）、卡片更新/交互回复、
   `POST /open-apis/im/v1/messages/:id/reactions`。
3. **驱动**：按 20/50 QPS 打 mock，统计 `feishu.send.dropped`、`feishu.send.rate_limited`、
   入站 dedup 命中与端到端延迟；断言 0 丢弃、429 重试 ≤2 次（`FEISHU_HTTP_MAX_RETRIES`）。

### 发送队列的容量口径（读代码可算的边界）

- `FeishuSendQueue`：每渠道 lane 数 = `min(4, send_workers)`（默认 2），lane 容量 =
  `send_queue_capacity`（默认 200）；令牌桶 `send_qps` 默认 45，突发额度 1 秒。
- 稳态吞吐上限 = `min(send_qps, workers / 平均单次发送延迟)`。按普通消息 ~80–120ms 估算：
  默认 2 workers ≈ 17–25 QPS；要稳定跑 50 QPS 需要 `send_workers=4` + `send_qps=50`，
  且平均延迟 ≤80ms，否则 lane 会被填满并开始丢普通消息（审批卡等 critical 任务最多等
  30s，再降级为调用线程内联，不丢）。
- 入站侧 `inbound_max_concurrent` 默认 64，与出站队列互不影响。
- 流式回复会在同一消息上反复更新卡片，按目标 id 哈希到同一 lane 串行；一条长回复的
  分片更新会占住 lane，算 50 QPS 时要把这部分折算进"平均单次发送延迟"。

## 4. 已知限制

- 脚本不覆盖前端首屏渲染与滚动帧率（需要浏览器侧采集，另见 `aiworker-ui` 的 Lighthouse/Performance 记录方式）。
- `DURATION_SEC` 到期会 abort 连接，服务端 RunState 要等空闲清理（默认 30 分钟）才释放；大并发压测后建议重启或缩短 `aiworker` 空闲阈值再复测。
- 压测数据会写入会话/消息表，务必使用独立数据库。
- **传输抖动的尾延迟已收敛（2026-11-26）**：连接建立阶段失败
  （`HTTP/1.1 header parser received no bytes`、`Connection reset/refused`、
  `Broken pipe`、`PrematureClose`）已从 `SERVER_ERROR` 拆出为 `CONNECT_ERROR`，
  按 `{150, 300, 600, 1200, 2000}ms` 重试（封顶 2s），不再出现 3s/6s/12s/24s/48s
  的秒级放大。判读日志时看 `Retry attempt ... (prev type=CONNECT_ERROR)`，其 delay
  应 ≤2s；若仍出现 `prev type=SERVER_ERROR` 且 delay ≥3s，说明命中的是 5xx/TLS
  链路，另属异常。
- **500 并发需真机分离（2026-11-26）**：单机跑 500×2.5min（`DURATION_SEC=120`、
  10% 慢客户端）得到 1,642 流 / 708 成功 / 934 deadline、TTFT p50 100ms 但 p95 117.6s。
  该结果不是应用侧容量问题，证据链：
  - 桩侧（4 worker `node:cluster` 复跑，单进程更差）`served` 合计恰为 1,642（=客户端
    流数），结束时 `active=0`，说明请求全部到达并回写完；
  - 服务端 `perf_summary` 全窗口 n=1,589，`total_ms` p50 1.8s、p90 120.1s——长尾精确
    贴着客户端 120s deadline，是客户端断开后上游读取被取消/背压传导所致；
  - 准入拒绝 0、`http`/`transport` 错误 0，运行末段（客户端发完请求后）`total_ms`
    p99 仅 2.4s。
  单机三进程（JVM + 桩 + Node 压测端）在 500 并发 + 10% 慢读下自饱，压测端事件循环
  跟不上。500 并发结论必须用真实 provider + 独立负载机复测；本机不再调参。
- **空 400 不是桩噪声（2026-11-26 定位并修复）**：`status=400 BAD_REQUEST, body=` 曾被
  当成 Node 桩/Windows loopback 噪声，实际是产品侧 SSE 请求强制 `Connection: close`
  被 JDK HttpClient 半关连接、又被 Node 解析器回 400 的竞态（60+ 并发下约一半流失败）。
  修复后（SSE 剥离该头）同一桩在 200 并发下空 400 计数为 0；桩侧偶发 `ECONNRESET`
  属于空闲连接被 Node `keepAliveTimeout` 回收，由 `CONNECT_ERROR` 亚秒重试吸收。
  如果复测又看到成片的空 400，先确认跑的 jar 是否包含
  `OpenAiCompatibleChatModelBuilder.stripConnectionHeaderFilter`。