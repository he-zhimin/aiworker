# AIWorker 完整对齐 LoopForge 架构设计

> **状态：** 待用户 review
> **日期：** 2026-12-02
> **目标：** 在保留 AIWorker 现有能力的前提下，补齐 LoopForge 的工程交付运行时、治理与生态能力。
> **实施约束：** 本文件只定义架构与验收边界，不替代后续逐项实施计划。

## 1. 背景与审计边界

LoopForge 的本地审计快照位于 `D:\Users\084539\Downloads\LoopForge-main (1)\LoopForge-main`，文件时间为 2026-11-24，包含 v0.4.2 后的 Unreleased 改动。远端 GitHub 当前状态未能访问，因此本设计以该快照为基线；实施前需再次核对远端差异。

AIWorker 已具备：

- 多渠道、员工、技能、知识库、记忆与桌面桥接；
- ACP 执行、工具调用、审批与全局审计；
- Agent Team、任务板、工作流草稿/编译/发布；
- 线性工作流执行、有限 fan-out/collect、审批暂停恢复；
- 可选聊天租约与 SSE 事件持久化；
- Docker Shell 沙箱原型。

主要差距不是自动化工具数量，而是缺少 LoopForge 式“需求 → 工作区 → DAG 执行 → 验证门禁 → 产物 → PR/MR → 成本与质量评估”的工程交付闭环。

## 2. 目标

1. 以 Workflow 作为确定性交付骨架，以 Agent Team 作为节点内动态协作机制。
2. 将当前线性工作流升级为可恢复、可并行、可审计的 DAG 运行时。
3. 补齐代码工作区、产物契约、checkpoint、验证门禁和远程 Runner。
4. 补齐需求聚合、多仓库交付、PR/MR 合入跟踪和 GitHub Issue 同步。
5. 补齐金额成本、统一遥测、运行后评估与配置回写闭环。
6. 通过公共操作目录对外提供 REST 与 MCP 能力。
7. 保留 AIWorker 现有渠道、认证/RBAC、ACP、工具、技能、记忆、审批审计和桌面桥接。
8. 所有新能力默认关闭或保持旧行为，可按模块逐步启用。

## 3. 非目标

- 不重写 AIWorker 现有 Agent Runtime。
- 不用 Agent Team 替代确定性 Workflow。
- 不引入 Redis、Kafka、RabbitMQ、Elasticsearch 或向量数据库。
- 不把 Docker socket 当作不可信多租户隔离边界。
- 不为对齐而恢复 LoopForge 已移除的旧群协作写入口。
- 不在本阶段实现完整企业身份系统或未开源的 Tracker 插件。
- 不直接修改已应用的 Flyway 迁移。

## 4. 核心决策

### 4.1 Workflow 与 Agent Team 的边界

**Workflow 负责：**

- 不可变流程快照与版本发布；
- 节点依赖、并行、汇合、条件和失败路径；
- attempt、rework、拒绝回退和超时；
- 审批、质量门禁、产物验收；
- 暂停、恢复、崩溃重建和租约 fencing；
- 成本、遥测、审计和运行评估。

**Agent Team 负责：**

- 单个工作流节点内部的动态分工；
- 开发、测试、审查等员工的并行或串行协作；
- 节点内子任务汇总与冲突处理；
- 受团队关系约束的委派边界。

**约束：**

- Team 节点只能返回最终节点结果，不能自行发布流程、跳过门禁或改写工作流定义。
- Team 子代理必须挂在父节点 attempt 下，取消父节点时级联取消。
- Team 的动态协作不得破坏 Workflow 的可恢复语义。

### 4.2 执行模型

```text
需求/事件/定时器
        |
        v
Workflow Definition + Immutable Revision
        |
        v
DAG Scheduler
  - ready nodes
  - dependency edges
  - retry/rework policy
  - lease + generation fencing
        |
        +--> Agent Node -----> ACP Runtime
        +--> Team Node ------> Agent Team / Subagents
        +--> Script Node ----> Sandbox / Runner
        +--> Approval Node --> Human Approval
        +--> SOP Node --------> Child Workflow Run
        |
        v
Artifact Contract + Verification Gates
        |
        v
Workspace / Preview / PR-MR Delivery
        |
        v
Cost + Telemetry + Run Evaluation
```

### 4.3 持久化与事件

- 使用 MyBatis-Plus 与 Flyway，保持现有技术栈。
- 工作流运行、节点运行、attempt、event、lease 均持久化。
- 工作流事件是权威执行记录；聊天 SSE 事件存储不直接复用为工作流日志。
- 多实例通过数据库 lease 和 generation fencing 保证单一有效执行者。
- 单实例默认关闭跨节点租约；启用后 fail-closed，避免重复执行代码交付副作用。

### 4.4 工作区与沙箱

- 每个运行拥有逻辑 workspace，可包含多个仓库 checkout。
- workspace 支持 checkpoint、恢复、空闲回收和租约续期。
- Docker 用于可信团队隔离执行；native/Runner 用于特定部署环境。
- Docker socket、宿主路径、Git 凭据和 MCP token 按信任等级显式授权。
- 默认不允许不可信租户访问宿主 Docker socket。

## 4.5 实施纠偏

- **权限开关化：** workspace/project 人类权限默认保持现有单公司行为，通过独立配置启用；启用后写接口按成员角色校验，避免破坏存量部署。
- **Workflow 租约独立：** 不复用聊天租约的 fail-open 语义。Workflow lease 必须 fail-closed，并使用 generation fencing 防止旧执行者回写。
- **生态适配后置：** Local/CLI 和托管 CLI 生命周期属于生态适配层，不阻塞 Phase 1～9 的核心交付闭环。
- **分阶段计划：** 由于完整对齐包含多个独立子系统，每个 Phase 在进入时生成独立实施计划；Master Roadmap 只维护依赖和验收门禁。

## 5. 目标领域模型

### 5.1 Workflow

- `WorkflowDefinition`：名称、版本、状态、项目、标签、环境、预览合约。
- `WorkflowRevision`：不可变 JSON 快照、发布说明、发布人、发布时间。
- `WorkflowNode`：`agent/team/script/approval/sop`。
- `WorkflowEdge`：依赖边、条件、成功/失败语义。
- `WorkflowRun`：输入快照、流程快照、状态、责任人、开始/结束时间。
- `WorkflowNodeRun`：节点状态、attempt、rework、输出引用、错误。
- `WorkflowEvent`：顺序号、类别、节点、阶段、负载、时间。
- `WorkflowLease`：owner、generation、过期时间、心跳。

### 5.2 节点策略

- `maxAttempts`：最大执行尝试次数。
- `maxReworks`：最大返工次数。
- `rejectTo`：审批或门禁拒绝后回退的节点。
- `onFailure`：`fail/reject`。
- `retryStrategy`：`targeted_fix/full_redo`。
- `timeoutSecs`：节点超时。
- `artifactContract`：节点产物合约。

### 5.3 产物

- 相对 workspace 路径；
- 媒体类型；
- required；
- manifest；
- SHA-256；
- 字节数；
- 所属仓库；
- 子 SOP 交接引用。

### 5.4 角色质量资产

- prompt、rules、skills、MCP、platform MCP、knowledge base；
- hooks；
- executor/model/effort；
- loop policy；
- human intervention points；
- artifact outputs；
- verification gates。

验证门禁：

- mode：`command/manual/mr`；
- stage：`after_execution/before_publish`；
- onFailure：`loop/reject/fail/human`；
- executionScope：`run/repositories`。

### 5.5 需求与交付

- 需求：项目、负责人、来源、状态、SOP、运行、仓库、分支、MR、历史。
- 多仓库：每仓库独立工作分支和交付 MR。
- GitHub Issue：外部 ID、URL、状态映射、同步时间。
- 直接交付：对话工作区产生的代码修改与需求关联。

### 5.6 成本与评估

- 价格版本：模型、provider、输入/输出/缓存/reasoning 单价、币种、有效期。
- 成本状态：`reported/estimated/unknown`。
- 运行评估：控制流、耗时、工具浪费、Token 效率、错误恢复、交付完整性。
- 建议类型：更新节点策略、新增/删除角色门禁、追加角色 prompt。

## 6. 分阶段实施范围

### Phase 0：基础修复与验证基线

- 修复 Dockerfile ENTRYPOINT 重复。
- 修复沙箱 UID 与宿主工作区权限。
- 修复产物路径祖先目录交换 TOCTOU。
- 停止占用 jar 的旧服务后执行全量 Maven 验证。
- 增加真实 Docker 冒烟测试。
- 明确 Docker socket 信任边界。

验收：全量构建成功；沙箱写文件、命令退出码、超时、清理和禁网验证通过。

### Phase 1：Workflow DAG 执行内核

- 节点状态机与依赖调度。
- 并行分支、汇合、条件边和失败路径。
- `agent/team/script/approval/sop` 节点。
- 消费 `rejectTo/maxAttempts/maxReworks`。
- `targeted_fix/full_redo`。
- 不可变运行快照。
- 权威事件日志。
- workflow lease、generation fencing、崩溃恢复。

验收：崩溃后可恢复；旧执行者不能覆盖新状态；并行结果确定；重试和返工受限。

### Phase 2：Workspace、产物、Checkpoint 与预览

- 运行级共享 workspace。
- 多仓库 checkout。
- 文件级产物合约与校验。
- checkpoint/restore。
- 空闲回收。
- 用户 Git 凭据隔离。
- Docker/native 环境选择。
- 静态预览构建、归档、过期和访问授权。

验收：节点产物可验证；checkpoint 可恢复；预览可访问且受权限控制。

### Phase 3：角色质量资产与验证门禁

- verification gates。
- hooks、loop policy、人工干预点。
- executor/model/effort 能力目录。
- 门禁事件与审计。
- 门禁失败驱动 loop/reject/fail/human。

验收：门禁可阻止发布；人工门禁可暂停恢复；角色间门禁隔离。

### Phase 4：Agent Team 工作流节点

- `team` 节点适配器。
- 节点内动态委派与结果汇总。
- 子代理挂载父 attempt。
- 取消级联。
- 工具、审批、Token、产物统一审计。
- 保持现有团队关系边界。

验收：Team 节点可重试且无重复副作用；取消无孤儿；结果可审计。

### Phase 5：需求与多仓库交付

- 需求聚合模型。
- 多仓库、分支和 MR。
- PR/MR 创建、状态同步、合入跟踪。
- GitHub Issue 导入与回写。
- 对话直接交付关联。
- 需求级权限。

验收：一个需求可交付多仓库；MR 合入后需求正确完成；Issue 不重复导入。

### Phase 6：权限与沙箱信任模型

- workspace/project 人类角色。
- 写接口项目成员校验。
- 保留员工级 Agent 与数据源权限。
- 沙箱信任等级。
- 凭证与 token 注入规范。

验收：viewer 不能写；跨项目访问被拒绝；沙箱不能越界。

### Phase 7：公共操作目录与 MCP Server

- operation catalog。
- REST/MCP 同源 schema。
- stdio + Streamable HTTP。
- 调用者认证转发。
- 工具白名单与审计。

验收：REST/MCP 权限一致；未授权调用被拒绝；全程可审计。

### Phase 8：成本、遥测与运行评估

- 价格版本与金额核算。
- reported/estimated/unknown。
- 多维成本报表。
- 统一 telemetry。
- 运行评估与建议。
- 人工确认后生成新 revision。

验收：成本可追溯；未知价格明确；建议可审计、可回滚。

### Phase 9：Runner 出站执行

- Runner 注册、认证、版本协商。
- claim/heartbeat/control channel。
- task lease、取消、超时、结果回传。
- 远程 workspace/checkpoint/sandbox。
- 失败重派与旧任务隔离。

验收：远程任务可接管；断线不破坏平台状态；版本可回退。

### Phase 10：运行工作台与产品化

- 文件浏览器、SCM、交互终端。
- DAG、gate、artifact、attempt/rework 可视化。
- 需求交付详情。
- 通知治理。
- 安装、升级、回退、迁移。
- Local/CLI 与托管 CLI 生命周期。
- 完整用户验收。

验收：用户无需手工 SQL 或 API 完成一次需求到 MR 合入的交付。

## 7. 兼容性与迁移

- 旧 Workflow JSON 必须继续解析；旧运行继续按旧语义执行。
- 新字段只在 v2 运行器中生效，通过版本或能力开关隔离。
- 旧聊天 SSE 事件名和渠道行为不变。
- 新迁移从 V203 开始，提供 H2、MySQL、Kingbase 版本。
- 已应用迁移不修改；数据修复提供独立脚本和回滚。
- 新能力默认关闭，按 `aiworker.<module>.*` 配置启用。
- API 保持向后兼容；确需破坏性变更时引入新版本端点。

## 8. 安全与权限

- 所有工作区、项目、需求、运行和产物接口执行服务端权限校验。
- 工作流定义、运行输入和产物中禁止保存明文凭证。
- Git 凭据按用户和运行隔离，使用短时授权。
- MCP token 使用受限文件或短时凭证，不写入环境变量和日志。
- Shell 默认审批；沙箱启用后失败关闭，不回退宿主执行。
- 产物路径进行规范化、真实路径包含校验和符号链接防护。
- 审计记录操作者、业务单号、目标、结果和关键实际值。

## 9. 可观测性

- 工作流事件包含 `runId/nodeId/attempt/generation/seq`。
- telemetry 统一类别、阶段、工具、耗时、Token 和错误。
- 指标覆盖队列等待、执行耗时、门禁失败、重试、返工、恢复和成本。
- SSE 仅作为展示投影，不作为权威执行状态。

## 10. 测试策略

- 单元测试：状态机、调度、策略、产物校验、权限、成本计算。
- 集成测试：H2/MySQL/Kingbase 迁移、事务、锁、fencing、恢复。
- Docker 测试：真实命令、文件写入、超时、清理、资源限制、禁网。
- ACP 测试：会话恢复、权限请求、取消和输出归一化。
- 前端测试：工作流编辑、DAG 展示、运行详情、审批恢复、需求交付。
- 端到端：需求 → 工作区 → Team 节点 → 门禁 → 产物 → PR/MR → 合入。
- 故障注入：进程中断、数据库短暂不可用、Runner 断线、租约过期。

## 11. 主要风险与缓解

| 风险 | 缓解 |
|---|---|
| 一次性范围过大 | 按 Phase 独立交付和验收，不合并半成品 |
| DAG 与现有线性工作流冲突 | v1/v2 运行器并存，旧运行使用旧语义 |
| Agent Team 不确定性破坏可恢复性 | Team 仅是节点适配器，父节点控制 attempt 和取消 |
| Docker 权限与隔离不足 | 明确信任模型，默认关闭，关键路径真实测试 |
| 多数据库迁移不一致 | 三套迁移同步，迁移测试纳入 CI |
| 成本价格缺失 | 显式 unknown，不按零成本处理 |
| MCP 绕过权限 | 与 REST 共用 operation catalog 和权限校验 |
| Runner 旧任务回写 | lease + generation fencing，结果写入条件更新 |

## 12. 完成定义

“完整对齐 LoopForge”完成时，必须满足：

1. 用户可从需求创建代码交付流程。
2. Workflow 支持 DAG、并行、子 SOP、脚本、审批和 Team 节点。
3. 工作流可暂停、恢复、崩溃重建且不重复执行副作用。
4. 产物和验证门禁真实参与执行。
5. 多仓库交付和 MR 合入跟踪可用。
6. 工作区权限和沙箱信任边界明确有效。
7. REST 与 MCP 共享操作目录和权限。
8. Token、金额、成本状态和运行评估可用。
9. Runner 可远程执行并安全接管。
10. 用户可在 UI 工作台完成完整交付，无需手工 SQL 或 API。
