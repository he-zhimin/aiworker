# aiworker 项目深度分析与二次开发启动指南

> **版本**: v2.1.0-SNAPSHOT  
> **更新日期**: 2026-08-11  
> **技术栈**: Spring Boot 3.5 + Vue 3 + Electron + StateGraph 运行时

---

## 📋 目录

1. [项目概览](#项目概览)
2. [架构设计](#架构设计)
3. [核心模块详解](#核心模块详解)
4. [数据库设计](#数据库设计)
5. [启动方式详解](#启动方式详解)
6. [二次开发指南](#二次开发指南)
7. [常见问题与调试](#常见问题与调试)

---

## 🎯 项目概览

aiworker 是一个**企业级 AI Agent 平台**，定位为"你的超级大脑"，核心特点：

| 特性 | 说明 |
|------|------|
| **多厂商故障转移** | 14+ LLM 供应商链式路由 + 健康追踪 + 冷却机制 |
| **知识消化式加工** | LLM Wiki 自动构建结构化页面 + 页面级引用溯源 + `[[wikilink]]` 自动链接 |
| **多用户管理** | RBAC + 审批流 + 审计日志 + 运行时控制台 |
| **三大扩展接口** | SKILL.md(自进化) + MCP(三种传输) + ACP(Claude Code/Codex 桥接) |
| **五大交付表面** | Web控制台 + 桌面端(Electron+JRE) + WebChat Widget + 8大IM渠道 + 插件SDK |

### 核心区别：为团队而生
- **OpenClaw/Hermes** = 个人 CLI 工具，配置文件驱动
- **aiworker** = 企业级平台，Web Admin + RBAC + 审批 + 审计 + 运行时可见性

---

## 🏗️ 架构设计

### 业务架构（高层）
```
┌─────────────────────────────────────────────────────────────────┐
                        用户交互层 (5 Surfaces)
  ┌─────────┐ ┌─────────┐ ┌─────────┐ ┌─────────┐ ┌─────────┐
  │ Web UI  │ │ Desktop │ │WebChat  │ │ IM Ch.  │ │ Plugin  │
  └────┬────┘ └────┬────┘ └────┬────┘ └────┬────┘ └────┬────┘
       │           │           │           │           │
       └───────────┼───────────┼───────────┼───────────┘
                   ▼
┌─────────────────────────────────────────────────────────────────┐
                      网关/认证/路由 (Spring Security + JWT)
                   ▼
┌─────────────────────────────────────────────────────────────────┐
                      数字员工运行时
  ┌──────────────┐  ┌──────────────┐  ┌──────────────┐
  │ ReAct Agent  │  │Plan-Execute  │  │ Agent Teams  │
  │  (StateGraph)│  │  (StateGraph)│  │  (Task Board)│
  └──────┬───────┘  └──────┬───────┘  └──────┬───────┘
         │                 │                 │
         └─────────────────┼─────────────────┘
                           ▼
         ┌─────────────────────────────────────┐
         │      能力注册表                      │
         │  SKILL | MCP | ACP | Built-in Tools │
         └─────────────────────────────────────┘
                           ▼
┌─────────────────────────────────────────────────────────────────┐
              编排层: Workflow(7 step) + Trigger(6 pattern) + Wiki Transform
                           ▼
┌─────────────────────────────────────────────────────────────────┐
              数据层: PostgreSQL/MySQL/H2 + Flyway Migration
```

### 技术架构（模块视图）
```
aiworker/
├── aiworker-server/          # Spring Boot 3.5 后端核心
│   ├── agent/                # Agent 运行时
│   │   ├── graph/            # StateGraph 节点/边/状态
│   │   ├── context/          # 上下文管理/预算/截断
│   │   ├── delegation/       # 子 Agent 委派/心跳
│   │   ├── binding/          # 技能/工具/Wiki/MCP 绑定
│   │   └── progress/         # 运行时进度追踪
│   ├── workflow/             # 工作流引擎 (Pebble DSL)
│   ├── trigger/              # 触发器系统 (6 patterns)
│   ├── wiki/                 # LLM Wiki + Transformations
│   ├── skill/                # SKILL.md 管理 + LESSONS 自进化
│   ├── mcp/                  # MCP 客户端管理
│   ├── acp/                  # ACP 桥接
│   ├── channel/              # 8大 IM 渠道适配器
│   ├── memory/               # 工作区记忆
│   ├── content/              # 内容工作室
│   ├── document/             # 文档生成
│   ├── browser/              # Playwright 浏览器自动化
│   └── ... (security, audit, cron, model, etc.)
├── aiworker-ui/              # Vue 3 管理后台 SPA
├── aiworker-webchat/         # 嵌入式聊天 Widget
├── aiworker-plugin-api/      # 插件 SDK
├── aiworker-plugin-sample/   # 示例插件
├── aiworker-desktop/         # Electron 桌面端
└── docker/                   # Docker 部署配置
```

---

## 🔧 核心模块详解

### 1. Agent 运行时 (`aiworker-server/src/main/java/com/aiworker/agent/`)

**两种执行模式**：
- **ReAct** (`StateGraphReActAgent`) - 迭代推理：Think → Act → Observe 循环
- **Plan-and-Execute** (`StateGraphPlanExecuteAgent`) - 先规划再执行：Plan → Execute Steps → Summarize

**StateGraph 状态机节点**：
| 节点类型 | 文件 | 作用 |
|---------|------|------|
| `ReasoningNode` | 思考节点 | 调用 LLM 生成推理 |
| `ActionNode` | 行动节点 | 执行工具调用 |
| `ObservationNode` | 观察节点 | 处理工具结果 |
| `GoalEvaluationNode` | 目标评估 | 判断是否达成目标 |
| `PlanGenerationNode` | 计划生成 | Plan-Execute 模式生成计划 |
| `StepExecutionNode` | 步骤执行 | 执行计划中的单步 |
| `DirectAnswerNode` | 直接回答 | 简单问题直答 |

**关键特性**：
- **动态上下文裁剪** (`StructuredTruncator`, `PrefixBudgetPlanner`) - Token 预算管理
- **子 Agent 委派** (`SubagentController`, `SubagentHeartbeat`) - 并行/串行委派 + 心跳防双执行
- **工具循环防护** (`ToolLoopGuard`) - 防止无限工具调用
- **进度账本** (`ProgressLedger`) - 实时流式进度可视化

### 2. 工作流引擎 (`workflow/`)

**7 种 Step Mode**：
```java
sequential      // 顺序执行
fan_out         // 并行分发
collect         // 汇聚结果
conditional     // 条件分支
await_approval  // 人工审批卡点
dispatch_channel // 渠道分发
write_memory    // 写入记忆
```

**Pebble DSL** - JSON-first 编排，支持模板变量、条件表达式、循环。

### 3. 触发器系统 (`trigger/`)

**6 种 Pattern Type**：
| 类型 | 触发源 |
|------|--------|
| `cron` | 定时表达式 |
| `webhook` | HTTP 回调 |
| `channel_message` | IM 消息 |
| `agent_lifecycle` | Agent 创建/更新/删除 |
| `content_match` | 内容匹配(正则/关键词) |
| `workflow_completion` | 工作流完成 |

**事件治理（默认开启）**：去重、限速、Bot 自循环过滤、递归保护、未知模式 Fail-closed。

### 4. LLM Wiki 知识库 (`wiki/`)

- **消化管线**：原始材料 → Chunk → Embedding → 结构化页面
- **自动链接**：页面间自动生成 `[[wikilink]]`
- **引用溯源**：每句话可点击查看原始 Chunk
- **Transformations** (1.3.0+) - 模板化加工：Map-Reduce 聚合、Reverse-citation、JSON Schema 输出

### 5. 技能系统 (`skill/`)

**SKILL.md 结构**：
```markdown
---
name: skill-name
description: 技能描述
tools: [tool1, tool2]
---

# System Prompt
...

## Lessons (自动积累)
# LESSONS.md - 用得越多越聪明
```

- **Pre-flight 检查** - 安装前自动验证依赖
- **LESSONS.md 自进化** - 运行时自动积累经验
- **热加载** - 无需重启

### 6. 多渠道适配 (`channel/`)

| 渠道 | SDK | 连接方式 |
|------|-----|----------|
| 钉钉 | dingtalk-stream | WebSocket 长连 |
| 飞书 | lark-oapi | WebSocket + Event |
| 企业微信 | wx-java | 回调/事件 |
| 微信 | wx-java-mp | 公众号 |
| Telegram | TelegramBots | Long Polling/Webhook |
| Discord | JDA | Gateway WebSocket |
| QQ | - | - |
| Slack | slack-api + bolt-socket-mode | Socket Mode |

### 7. 浏览器自动化 (`browser/`)

- **Playwright** - 内嵌 Chromium，零配置
- **CDP 支持** - 可连接外部 Chrome
- **SSRF 防护** - 私网/IP 访问需显式开启
- **快照/交互** - accessibility tree ref + selector 交互

### 8. 文档生成工具 (`document/`)

**4 个 JVM 原生工具**（无需 Office/Node.js）：
| 工具 | 输出 | 依赖 |
|------|------|------|
| `DocxRenderTool` | .docx | Apache POI |
| `XlsxRenderTool` | .xlsx | Apache POI |
| `PptxRenderTool` | .pptx | Apache POI |
| `PdfRenderTool` | .pdf | Flying Saucer + OpenPDF |

---

## 🗄️ 数据库设计

### 支持的数据库
| 环境 | 数据库 | 说明 |
|------|--------|------|
| 开发 | H2 (内存/文件) | 零配置，`jdbc:h2:file:./data/aiworker` |
| 生产 | **PostgreSQL 16** | Docker Compose 默认 |
| 生产 | MySQL 8.0+ | Spring Profile `mysql` |
| 国产化 | KingbaseES | Profile `kingbase` (需手动装驱动) |

### Flyway 迁移
- 位置：`aiworker-server/src/main/resources/db/migration/`
- 命名：`V{version}__{description}.sql`
- 启动自动执行，版本表：`flyway_schema_history`

### 关键表结构（核心）
| 表名 | 用途 |
|------|------|
| `aiworker_user` | 用户/管理员 |
| `aiworker_agent` | 数字员工定义 |
| `aiworker_agent_binding_*` | 技能/工具/Wiki/MCP/Provider 绑定 |
| `aiworker_conversation` | 会话 |
| `aiworker_message` | 消息(含流式分段) |
| `aiworker_wiki_*` | Wiki 页面/Chunk/链接 |
| `aiworker_skill_*` | 技能包/版本/LESSONS |
| `aiworker_workflow_*` | 工作流定义/执行/步骤 |
| `aiworker_trigger_*` | 触发器定义/执行记录 |
| `aiworker_audit_log` | 审计日志 |
| `aiworker_model_provider` | LLM 供应商配置 |

---

## 🚀 启动方式详解

### 方式一：本地开发模式（推荐二次开发）

#### 前置要求
```bash
# Java 21 (必须)
java -version
# openjdk version "21.x.x"

# Maven 3.9+
mvn -version

# Node.js 20+ / pnpm 9+
node -version
pnpm -version
```

#### 启动后端
```bash
cd aiworker-server

# 方式 A: Maven 直接运行 (H2 内存库，零配置)
mvn spring-boot:run
# 启动端口: http://localhost:18088

# 方式 B: 指定 MySQL/PostgreSQL Profile
# mvn spring-boot:run -Dspring-boot.run.profiles=mysql
# mvn spring-boot:run -Dspring-boot.run.profiles=postgres

# 方式 C: 打包后运行
mvn clean package -DskipTests
java -jar target/aiworker-server-2.1.0-SNAPSHOT.jar
```

**后端启动成功标志**：
```
╔══════════════════════════════════════════════════════════════════════╗
║  aiworker is READY  ✓                                              ║
║  Web UI →  http://localhost:18088                                  ║
║  Swagger → http://localhost:18088/swagger-ui.html                  ║
╚══════════════════════════════════════════════════════════════════════╝
```

#### 启动前端
```bash
cd aiworker-ui

# 安装依赖
pnpm install

# 开发模式 (热重载)
pnpm dev
# 启动端口: http://localhost:5173
# API 代理到: http://localhost:18088

# 生产构建 (输出到 aiworker-server/resources/static)
pnpm build
```

**默认登录**：`admin` / `admin123`

---

### 方式二：Docker Compose 生产部署

#### 1. 准备环境变量
```bash
cp .env.example .env
```

#### 2. 编辑 `.env` **必须修改的项**：
```env
# 数据库密码 (必填，生产环境必须强密码)
DB_PASSWORD=your-strong-user-password-16chars+
DB_ADMIN_PASSWORD=your-strong-admin-password-different-from-above

# JWT 密钥 (生产必填，32+ 随机字符)
JWT_SECRET=$(openssl rand -base64 48)

# CORS 白名单 (生产必填)
aiworker_CORS_ALLOWED_ORIGINS=https://your-domain.com,https://admin.your-domain.com

# SearXNG 密钥
SEARXNG_SECRET=$(openssl rand -hex 32)

# 公开访问地址 (用于文件下载链接)
aiworker_PUBLIC_BASE_URL=https://your-domain.com
```

#### 3. 启动
```bash
# 后台启动
docker compose up -d

# 查看日志
docker compose logs -f aiworker-server

# 访问: http://localhost:18080 (映射容器 18088)
```

**服务端口**：
| 服务 | 容器端口 | 宿主机端口 |
|------|---------|-----------|
| aiworker-server | 18088 | 18080 |
| PostgreSQL | 5432 | 内部仅 |
| SearXNG | 8080 | 内部仅 |

---

### 方式三：桌面端开发/打包

#### 开发模式
```bash
cd aiworker-desktop

# 安装依赖
pnpm install

# 准备 JRE + JAR (需要先在 aiworker-server 打包)
pnpm run setup

# 启动开发模式 (Vite + Electron)
pnpm dev
```

#### 打包分发
```bash
# 全平台打包
pnpm run package:all

# 单平台
pnpm run package:mac      # macOS (DMG + ARM64/x64)
pnpm run package:win      # Windows (NSIS + Portable)

# 发布到 GitHub Releases
pnpm run publish:github
```

**两种构建变体**：
| 变体 | 大小 | 包含内容 |
|------|------|----------|
| `local` (全量) | ~530MB | JRE 21 + Spring Boot JAR，离线可用 |
| `remote` (轻量) | ~80MB | 仅 Electron 壳，需连接远程服务器 |

---

### 方式四：IDE 直接调试

#### IntelliJ IDEA (推荐)
1. **File → Open** 选择 `aiworker-server` 目录 (或根目录作为 Maven 多模块)
2. 等待 Maven 索引完成
3. 找到 `aiworkerApplication.java` 右键 **Run** / **Debug**
4. 前端在 `aiworker-ui` 目录单独用 WebStorm/VSCode 运行 `pnpm dev`

#### VS Code
```json
// .vscode/launch.json
{
  "configurations": [
    {
      "type": "java",
      "name": "aiworker Server",
      "request": "launch",
      "mainClass": "com.aiworker.aiworkerApplication",
      "projectName": "aiworker-server",
      "vmArgs": "-Dspring.profiles.active=dev"
    }
  ]
}
```

---

## 🛠️ 二次开发指南

### 目录结构约定

```
aiworker-server/src/main/java/com/aiworker/
├── agent/              # Agent 核心运行时
│   ├── graph/          # StateGraph 节点/边/状态定义
│   ├── context/        # 上下文/Token预算/截断
│   ├── delegation/     # 子Agent委派
│   └── binding/        # 能力绑定
├── workflow/           # 工作流引擎
├── trigger/            # 触发器系统
├── wiki/               # 知识库
├── skill/              # 技能系统
├── mcp/                # MCP 客户端
├── acp/                # ACP 桥接
├── channel/            # IM渠道适配器
├── memory/             # 记忆系统
├── content/            # 内容工作室
├── document/           # 文档生成
├── browser/            # 浏览器自动化
├── model/              # 模型管理/多厂商路由
├── tool/               # 内置工具
├── security/           # RBAC/JWT/审批
├── audit/              # 审计日志
├── cron/               # 分布式定时任务
└── web/                # Web公共组件
```

### 新增功能开发流程

#### 1. 新增内置工具
```java
// 1. 创建 Tool 类
@Component
public class MyCustomTool implements ToolCallback {
    @Override
    public String getToolDefinition() { ... }
    
    @Override
    public String call(String input, ToolContext context) { ... }
}

// 2. 在 ToolRegistry 注册 (或自动扫描)
// 3. 前端添加工具卡片展示
```

#### 2. 新增 Agent 节点 (StateGraph)
```java
// 1. 定义节点
@Component
public class MyCustomNode implements NodeAction<aiworkerState> {
    @Override
    public NodeResult apply(aiworkerState state) { ... }
}

// 2. 在 AgentGraphBuilder 中组装图
// 3. 定义边的转发逻辑 (Dispatcher)
```

#### 3. 新增 Workflow Step Mode
```java
// 1. 实现 StepExecutor 接口
@Component
public class MyCustomStepExecutor implements StepExecutor {
    @Override
    public StepMode getMode() { return StepMode.MY_CUSTOM; }
    
    @Override
    public StepResult execute(WorkflowExecutionContext ctx, StepDefinition step) { ... }
}

// 2. 在 WorkflowEngine 中注册
```

#### 4. 新增 IM 渠道适配器
```java
// 1. 实现 ChannelAdapter 接口
@Component
public class MyChannelAdapter implements ChannelAdapter {
    @Override
    public String getChannelType() { return "mychannel"; }
    
    @Override
    public void connect(ChannelConfig config) { ... }
    
    @Override
    public void onMessage(Message msg) { ... }
}

// 2. 前端添加渠道配置表单
```

#### 5. 新增数据库表
```sql
-- 1. 创建 Flyway 迁移脚本
-- aiworker-server/src/main/resources/db/migration/V2.1.1__add_my_table.sql

CREATE TABLE aiworker_my_table (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    name VARCHAR(100) NOT NULL,
    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP
);

-- 2. 创建 Entity + Mapper + Service + Controller
-- 遵循现有命名规范: Entity/Mapper/Service/Controller
```

### 代码规范

| 规范 | 说明 |
|------|------|
| **包命名** | `com.aiworker.{domain}.{layer}` |
| **实体类** | `XxxEntity` + Lombok `@Data` `@Builder` |
| **Mapper** | `XxxMapper` 继承 `BaseMapper<XxxEntity>` |
| **Service** | 接口 `XxxService` + 实现 `XxxServiceImpl` |
| **Controller** | `XxxController` + `@RestController` `@RequestMapping("/api/xxx")` |
| **DTO** | `XxxDTO` / `XxxVO` / `XxxRequest` |
| **异常** | 统一 `GlobalExceptionHandler` + `BusinessException` |
| **事务** | `@Transactional` 仅在 Service 层 |

### 前端开发规范

```
aiworker-ui/src/
├── api/              # API 请求封装 (按模块)
├── components/       # 通用组件
├── views/            # 页面视图 (按菜单结构)
│   ├── agent/        # 数字员工
│   ├── workflow/     # 工作流
│   ├── wiki/         # 知识库
│   └── ...
├── stores/           # Pinia 状态
├── router/           # 路由配置
├── utils/            # 工具函数
└── styles/           # 全局样式
```

- **组件命名**：`XxxView.vue` (页面) / `XxxCard.vue` (卡片) / `XxxForm.vue` (表单)
- **API 调用**：统一使用 `useApi()` composable
- **状态管理**：Pinia store 按模块拆分 (`useAgentStore`, `useWorkflowStore`)
- **国际化**：所有文本使用 `t('key')`，key 在 `locales/zh-CN.ts` / `en-US.ts`

---

## 🧪 测试与调试

### 后端测试
```bash
cd aiworker-server

# 运行所有测试
mvn test

# 运行特定测试类
mvn test -Dtest=AgentGraphBuilderTest

# 运行 media-gen 标签测试 (图片/视频生成)
mvn test -Pmedia-gen

# ArchUnit 架构测试
mvn test -Dtest=*ArchitectureTest
```

### 前端测试
```bash
cd aiworker-ui

# 单元测试
pnpm test

# 监视模式
pnpm test:watch

# 类型检查
pnpm lint
```

### 调试技巧

#### 1. Agent 运行时调试
```java
// 在 AgentGraphBuilder 或节点中添加断点
// 关键类: StateGraphReActAgent, StateGraphPlanExecuteAgent
// 状态查看: aiworkerStateAccessor.getState()
```

#### 2. 流式输出调试
```bash
# 查看 SSE 事件流
curl -N http://localhost:18088/api/agent/chat/stream \
  -H "Authorization: Bearer <token>" \
  -d '{"agentId":1,"message":"测试"}'
```

#### 3. 数据库调试 (H2 Console)
```bash
# 开发模式启用 H2 Console
# application-dev.yml:
spring:
  h2:
    console:
      enabled: true
      path: /h2-console
# 访问: http://localhost:18088/h2-console
# JDBC URL: jdbc:h2:file:./data/aiworker
```

#### 4. 远程调试 (IDE)
```bash
# JVM 远程调试参数
-agentlib:jdwp=transport=dt_socket,server=y,suspend=n,address=*:5005
```
在 IDE 配置 Remote JVM Debug: `localhost:5005`

---

## ❓ 常见问题与调试

### 启动失败

| 现象 | 原因 | 解决 |
|------|------|------|
| `java: not found` | 未装 JDK 21 | 安装 JDK 21 (推荐 Temurin/Eclipse Adoptium) |
| `Address already in use: 18088` | 端口占用 | `lsof -i:18088` 杀掉进程或改端口 |
| `DB_PASSWORD is required` | Docker 缺少 .env | `cp .env.example .env` 并填写密码 |
| `Flyway migration failed` | 数据库版本不匹配 | 清空数据库卷 `docker compose down -v` 重建 |
| 前端 404 / 白屏 | 未构建或代理错误 | `pnpm build` 或检查 `vite.config.ts` proxy |

### 运行时问题

| 现象 | 排查方向 |
|------|----------|
| Agent 不回复 / 卡住 | 1. 查看 `aiworker_message` 表最新记录 2. Runtime Console 看进度 3. 检查 LLM Provider 健康状态 |
| 工具调用失败 | 1. Tool Guard 权限 2. MCP 连接状态 3. 参数校验错误 |
| 文件上传失败 | 1. `spring.servlet.multipart` 限制 2. 技能工作区路径权限 |
| WebChat 不显示 | 1. CORS 配置 2. `aiworker_PUBLIC_BASE_URL` 3. Widget 版本匹配 |

### 性能调优

| 场景 | 建议 |
|------|------|
| 长对话 Token 爆炸 | 调整 `LoopBudgetConfig` / `PrefixBudgetPlan` |
| 并发 Agent 多 | 增加 Tomcat 线程池 / 启用虚拟线程 (Spring Boot 3.2+) |
| 数据库慢 | 1. 检查 Flyway 索引 2. MyBatis Plus 分页优化 3. 读写分离 |
| 向量检索慢 | 1. 向量索引 (HNSW/IVF) 2. 降低召回数 3. 缓存热点查询 |

---

## 📚 关键资源链接

| 资源 | 地址 |
|------|------|
| 官方文档 |  |
| 在线演示 | https://claw-demo.aiworker.vip |
| GitHub 仓库 |  |
| 问题反馈 |  |
| 架构图 (业务) | `assets/architecture-biz-en.svg` |
| 架构图 (技术) | `assets/architecture-tech-en.svg` |

---

## 🎯 快速上手清单 (二次开发)

- [ ] 克隆仓库并切换到 `main` 分支
- [ ] 安装 JDK 21 + Maven + Node.js 20 + pnpm
- [ ] 运行 `mvn clean compile` 验证后端编译
- [ ] 运行 `cd aiworker-ui && pnpm install && pnpm dev` 启动前端
- [ ] 运行 `cd aiworker-server && mvn spring-boot:run` 启动后端
- [ ] 访问 `http://localhost:5173` 登录 `admin/admin123`
- [ ] 阅读 `aiworker-server/src/main/java/com/aiworker/agent/graph/` 理解 StateGraph
- [ ] 尝试新增一个简单的内置 Tool 并注册
- [ ] 阅读 `aiworker-ui/src/views/agent/` 理解前端页面结构
- [ ] 配置一个 LLM Provider (Settings → Models) 测试对话
- [ ] 探索 Workflow / Wiki / Skill 创建流程

---

## 📝 版本历史参考

| 版本 | 日期 | 核心特性 |
|------|------|----------|
| v2.1.0 | 开发中 | 当前开发版本 |
| v2.0.0 | 2026-07-26 | Agent Teams 团队协作、任务板、执行租约 |
| v1.8.0 | 2026-07-12 | Content Studio 内容工作室、去AI化、发布链 |
| v1.7.0 | 2026-07-04 | 审批闭环、运行总览、Token明细、开放API |
| v1.6.0 | 2026-06-22 | 双段技能加载、execute_code、Vision持久化 |
| v1.5.0 | 2026-06-04 | Goal清单、Wiki自维护、记忆隔离 |
| v1.4.0 | 2026-05-23 | 持续目标、子Agent委派树、工作空间RBAC |
| v1.3.0 | 2026-05-13 | 工作流引擎、触发器、Wiki加工器、多模态旁路 |

---

> **提示**：aiworker 采用 **Apache 2.0 协议**，可自由用于商业项目。二次开发建议基于 `main` 分支创建 feature 分支，遵循 Conventional Commits 规范提交 PR。
