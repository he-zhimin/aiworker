# 把 AI 变成一支团队：开源数字员工平台 AIWorker 全解析

> 大多数 AI 工具给你一个聊天框。AIWorker 想给你的是一支可以分工、可以授权、可以审计的团队——并且用一个 JAR 包、跑在你自己的机器上。

![封面](docs/images/article/00-cover.png)

技术观察 · 企业级 Agent 平台 · 基于 v2.1.0-SNAPSHOT

这两年我们见过太多「AI 助手」：一个对话框、一次检索、一段生成。它们对一个人很好用，但一旦放到团队里，问题立刻变成另一组——谁能用、用了什么工具、花了多少 token、模型挂了怎么办、知识沉淀在哪里、危险操作谁批准。

AIWorker（中文名「太一」，slogan「你的超级大脑」）是一个 Apache 2.0 开源的企业级 AI Agent 平台。它没有把答案押在「更大的模型」上，而是把推理、知识、记忆、工具、多渠道入口和企业管控，从第一天就当成一套系统来设计。

## 01　从「聊天框」到「数字员工」

AIWorker 的基本单位不是会话，而是**员工**。每位数字员工都有自己的角色、目标、背景故事、头像与配色，以及明确绑定的技能与工具边界。仓库内置 5 个职业模板（产品研究员、客户支持、知识管理员、数据分析师、行政助理），也可以按需创建。

运行时提供两种模式：**ReAct** 做迭代推理（Think → Act → Observe），**Plan-and-Execute** 先规划再逐步执行。两者都跑在 StateGraph 状态机上，而不是「一次 RAG 调用披件外套」。对话侧支持流式输出、思考过程展示、工具调用卡片；记忆则按账号隔离个人记忆，并提供员工级共享记忆。

![图 1　员工工作室](docs/images/article/03-employees.png)

## 02　一张图看懂系统全景

项目仓库自带的业务架构图，把整个系统收敛成「一个中心 + 若干支柱」：

![图 2　业务架构全景](docs/images/article/10-architecture-biz.png)

从图上看，结构是清晰的三层：

- **用户触点**：Web 控制台、桌面端、WebChat、IM 渠道、API，五个入口共用同一套运行时。
- **中心与能力**：数字员工居中，左侧是知识系统，右侧是技能 / MCP / ACP 与安全审批；工具、技能、MCP、ACP 收敛进同一个能力注册表，每位员工独立绑定。
- **底座**：业务编排（团队任务板 + 工作流 + 触发器）、记忆与 Dreaming、模型池与 Failover、多模态创作，再往下是数据库与 Flyway 迁移。

## 03　三个真正拉开差距的设计

### 3.1　模型挂了，AI 不挂

Key 过期、厂商 401、网络抖动、配额耗尽——这些是生产环境的常态。AIWorker 支持 14+ 家供应商链式路由（DashScope、OpenAI、Anthropic、Gemini、DeepSeek、Kimi、Ollama、LM Studio、MLX 等），内置的 **Provider Health Tracker** 会把连续失败的供应商放进冷却窗口，避免每轮对话都去撞同一面墙。用户侧看到的，只是回答正常完成。在「设置 → 模型」里拖动供应商优先级，健康面板实时显示状态。

### 3.2　知识会自己长出链接

上传 PDF、一批 Markdown 或抓取的网页，**LLM Wiki** 会把原始材料消化成结构化页面，页面之间自动生成 `[[链接]]`，并保留每一句话的来源。点开引用抽屉就能看到原始 chunk。1.3.0 之后的「加工器引擎」进一步把 Wiki 从检索索引升级为处理流水线：自定义模板、跨原料 map-reduce 聚合、reverse-citation 绑定源 chunk、JSON Schema 约束输出，每个模板还能独立选模型。

这是**仓库**和**图书馆**的区别：前者只负责存，后者负责整理、互链与溯源。

![图 3　知识库 LLM Wiki](docs/images/article/07-wiki.png)

### 3.3　一个产品，五个入口

| 入口 | 定位 |
|---|---|
| Web 控制台 | 完整管理后台，含运行时控制台 |
| 桌面端 | Electron + 内嵌 JRE 21，无需预装 Java |
| WebChat Widget | 一个 script 标签嵌入任意网站 |
| IM 渠道 | 钉钉 / 飞书 / 企业微信 / 微信 / Telegram / Discord / QQ / Slack |
| 插件 SDK | Java 模块，供第三方扩展能力包 |

同一个大脑、同一份记忆、同一套工具，只是门不同。这一点在企业里比「支持多少渠道」更重要：员工在飞书里问过的事，回到 Web 控制台仍然记得。

## 04　不是一个人干活：Agent Teams

2.0.0 之后，AIWorker 引入了团队协作：一个 Lead 员工带一群成员，围着**共享任务板**工作。你对 Lead 说一句目标，它拆成任务上板，用 `blockedBy` 声明依赖；派发引擎把任务并行分给成员，前置结果自动传给下游，完成结果回报给 Lead 汇总。

工程细节值得单独一提：执行租约 + 心跳杜绝双重执行；取消即中断正在运行的成员会话；敏感任务停在 `in_review` 等人审批。交付物（docx / pptx / xlsx / pdf）登记到任务可下载，任务时间线记录全程，还能跳进任意成员的子会话逐字查看执行过程。Plan-and-Execute 型 Lead 的计划会整体移交任务板——会规划的 Lead，规划能力本身就是编排能力。

![图 4　团队协作任务板](docs/images/article/05-teams.png)

## 05　能力怎么接进来：技能 / MCP / ACP

| 方式 | 解决什么 |
|---|---|
| **SKILL.md** | manifest + prompt + 工具列表，附带 LESSONS.md 沉淀经验；8 个起步模板、5 步创作向导，安装前跑 Pre-flight 检查 |
| **MCP** | stdio / SSE / Streamable HTTP 三种传输接入外部工具服务器，且每位员工独立绑定，工具不会串到别人的工具栏 |
| **ACP** | 把 Claude Code、Codex 这类编码 Agent 以「员工」身份接入，桥接成技能卡与包装工具 |

能力必须有边界，因此配套 **Tool Guard**：RBAC + 审批流 + 文件路径保护。敏感工具调用走可审计的审批闸门，而不是一句「已执行」。

![图 5　技能管理](docs/images/article/08-skills.png)

## 06　编排、可见性与企业管控

**工作流（Workflow）**把多位员工与系统动作按线性 step DSL 串成可发布、可触发、可重放的流程，提供 7 种 step mode：`sequential / fan_out / collect / conditional / await_approval / dispatch_channel / write_memory`。编辑器是 JSON-first（Monaco + JSON Schema + Pebble 静态检查），也可以用一句话生成草稿。

**触发器（Trigger）**把「系统里发生的事」接到工作流或员工对话上，支持 6 种 pattern：cron、webhook、channel_message、agent_lifecycle、content_match、workflow_completion。事件治理默认开启：去重、单触发器限速、bot 自循环过滤、A→B→A 递归保护、未知 pattern fail-closed。

运维侧最实用的是 **Admin 运行时控制台**（后台 → 系统 → 运行时）：谁在跑、跑到哪一步、占多少 token、卡住了一键回收。流式输出分阶段显示（思考 / 工具 / 回答），SSE 每事件带 ID 支持安全重连。

![图 6　仪表盘](docs/images/article/02-dashboard.png)

![图 7　对话界面](docs/images/article/04-chat.png)

企业就绪部分还包括：RBAC + JWT、供无人值守脚本与 CI 使用的 Personal Access Token、Webhook 出站 HMAC-SHA-256 签名、Cron 分布式锁（多实例不双发）、完整审计事件流，以及 Flyway 管理 schema 升级。生产用 MySQL，开发用 H2，代码零改动。

![图 8　渠道管理](docs/images/article/06-channels.png)

## 07　一个有意思的自证：内容工作室

1.8.0 之后，AIWorker 内置了一个叫「内容工作室」的招牌场景：预置员工把一句话变成可发布成品，链路是**选题 → 搜集 → 成文 → 配图 → 去 AI 化 → 排版 → 交付**。微信公众号文章会以内联样式 HTML 直接进入草稿箱，正文图片自动上传至微信；小红书笔记打包成不少于 3 张竖版 3:4 卡片并在线预览。

更值得注意的是两个「工程化」细节：「去 AI 化」不是一句口号，而是对着一个**可度量的 AI 痕迹评分**反复跑；每次交付都经过合规扫描，并记入按选题指纹去重的**内容日历**。多模态能力也是一等公民——语音、图片、音乐、视频、3D，加上 JVM 内的 4 个文档生成工具（Docx / Xlsx / Pptx / Pdf RenderTool），把 Markdown 直接渲染成 Office 文件，不 fork 子进程、不依赖 npm 或本机 Office。

换句话说，这个平台本身就把「写一篇图文并茂的公众号文章」当成了一条可以编排、可以验收的业务流程。对内容团队而言，这比多一个聊天框有价值得多。

## 08　技术栈与十分钟上手

| 层 | 选型 |
|---|---|
| 后端 | Java 21、Spring Boot 3.5、Spring AI、StateGraph、MyBatis-Plus、Flyway |
| 前端 | Vue 3、TypeScript、Vite、Element Plus、ECharts |
| 桌面端 | Electron + 内嵌 JRE 21 |
| 数据库 | 开发 H2；生产 MySQL / PostgreSQL / Kingbase |
| 交付 | 单 JAR；Web / IM / WebChat / 桌面共用同一套运行时 |

![图 9　技术架构](docs/images/article/11-architecture-tech.png)

本地起一套开发环境，两条命令：

```bash
mvn -DskipTests -pl aiworker-server -am clean package
java -jar aiworker-server/target/aiworker-server-2.1.0-SNAPSHOT.jar

cd aiworker-ui && pnpm install && pnpm dev
```

浏览器打开 `http://localhost:5173`，默认管理员 `admin / admin123`。Docker 部署则是 `cp .env.example .env && docker compose up -d`。

> **安全提示**：默认密码必须第一时间修改；生产环境还需配置独立的模型 Provider，并显式设置 `JWT_SECRET`——近期版本已把 compose 中的该变量改为缺失即拒绝启动，避免容器沿用公开可知的内置密钥签发 JWT。

文档体系也做得比较完整：应用内左侧「帮助文档」（路由 `/docs`），仓库内有 80+ 篇中英文文档，`docs/` 下是 AI Coding、Wiki、团队、渠道等专题设计文档，二次开发可直接从 `PROJECT_ANALYSIS.md` 入手。

## 09　适合谁，以及不适合谁

**适合**：已经在生产跑 Java 服务、希望把 AI 能力直接并入现有体系的团队；需要多用户、审批与审计，而不是一个人一台笔记本的场景；对单一模型厂商故障敏感、要求数据不出内网的组织。

**不太适合**：只想快速要一个聊天框、习惯纯 CLI 与手工配置文件调优的个人开发者——这类需求用更轻的单用户工具反而更合适。

这一点项目文档自己也说得很直白：同类型的个人 AI 平台社区规模更大，而 AIWorker 押注的是「给团队用的那一版」——每位数字员工、每个模型、每个工具都有 RBAC，危险动作自动暂停等审批，运维能实时看到几十位员工跑在多家供应商上的状态。

> AI 正在从「一个更聪明的对话框」变成一层基础设施。基础设施的评价标准从来不是演示效果，而是：出故障能不能自己绕过去、多人用能不能管住、跑久了知识能不能沉淀、出事了能不能查清楚。AIWorker 值得看一眼，正是因为它把这些问题当成了一等公民。

---

本文基于仓库 README_zh.md、PROJECT_ANALYSIS.md、CHANGELOG.md 及项目自带截图与架构图整理，版本 v2.1.0-SNAPSHOT，Apache 2.0 许可。截图基于本地运行的管理员账号演示，普通账号按权限会看到不同菜单。
