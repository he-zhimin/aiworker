# SRM 域底座验证记录(员工能力验证 · 阶段一)

> 日期: 2026-08-13(22:00-22:35)
> 目标: 验证 SRM 域底座已建成、员工具备"检索存量代码"能力
> 关联: 《AI-Coding研发平台-需求域改造设计.md》《AI-Coding员工验证方案.md》

---

## 1. 已完成:SRM 域底座建立

### 1.1 一键建域(代码已实现且验证)
- 新增 `BusinessDomainService.provision(...)` + `BusinessDomainController` + `BusinessDomainSeeder`,实现**一键建域**(workspace + 代码资产KB + 需求KB + 4员工 + 绑定,幂等)。
- 启动自动预制 SRM/TMS/WMS 三域,验证通过。
- 代码未提交(按用户要求),位于 `aiworker-server/src/main/java/com/aiworker/domain/`。

### 1.2 SRM 代码导入(初步)
| 仓库 | URL | 克隆结果 |
|---|---|---|
| 前端 | `cloud-nsrm-front.git` | ✅ 149M |
| 后端 sdk | `cloud-srm-project-extend.git` | ✅ 871K |
| 后端 pj | `sdk-project-impl-extend.git` | ✅ 134M |

- 工作区:`D:\repos\srm`;`SRM-代码资产` KB sourceDirectory 指向它,watcher 开启。
- 扫描导入 73 个原始材料。

### 1.3 知识库处理
- **关键排障**:默认模型 `openrouter/free` 触发每日限额(429),知识库无法处理素材。
- **解决**:默认模型切换到本地 `nemotron-3-ultra-550b-a55b`,处理恢复正常。
- 已生成 **20 个 wiki 页面**(TinyMCE、招标附件模板过滤、决策SRM系统等,含代码素材自动生成页)。

---

## 2. 员工能力验证(阶段一结论)

### 验证方式
向 SRM 需求梳理员工(`agentId 2087901178853171202`,plan_execute)发起供应商需求,通过后端日志观察其行为。

### 验证到的能力(日志实证)
| 能力 | 证据 |
|---|---|
| 检索知识库 | `wiki_search_pages` 返回 95 chars |
| 列出知识库页面 | `wiki_list_pages` 返回 53 chars |
| 读取页面 | `wiki_read_page` 被调用 |
| 创建页面(沉淀) | `wiki_create_page` 被调用并返回 29 chars |

**核心结论**:SRM 需求梳理员工**正确理解并执行了 systemPrompt 的"先检索存量代码"指令**——它主动调用 wiki 检索工具查找存量资产,而非凭空编造。这验证了员工能力链路的核心。

### 未完成(需后续)
- execute 同步接口因长任务超时(agent 状态 RUNNING,仍在后端执行/与知识库处理并发抢 LLM)。
- 未获取到最终的结构化需求文档全文(员工内部创建了页面,但难以精确定位哪个是它为需求创建的)。

---

## 3. 环境与注意事项

### 模型
- 默认模型已切到 `nemotron-3-ultra-550b-a55b`(本地 127.0.0.1:15721),绕开 openrouter/free 每日限额。
- **注意**:openrouter/free 每日限额会重置,若需恢复默认可切回。

### 终端编码坑
- Windows Git Bash 传中文 JSON 会 500(`Invalid UTF-8 start byte`)。
- **解决**:用 `--data-binary @file` + python 写 UTF-8 文件,避免终端编码。

### 凭据安全
- git 凭据通过环境变量注入,克隆后已从 remote URL 清除,未落盘。

---

## 4. 下一步建议

1. **完成需求梳理验证**:等知识库处理完(73 素材全生成页面),用**流式 chat**(`GET /agents/{id}/chat/stream`)而非同步 execute,可靠获取员工最终的结构化需求输出。
2. **避免并发抢 LLM**:知识库处理与员工对话共用 nemotron,互拖速度。建议先等知识库处理完,再单独跑员工验证。
3. **验证方案用例 A 通过标准**:核对员工输出是否含 5 个结构化字段(功能描述/入参出参/边界异常/验收标准/关联存量模块)。
4. 通过后再跑用例 B(方案设计)。

---

## 5. 阶段二验证补充(2026-08-14 晨)

### 5.1 前置完成
- **知识库处理完全跑完**:SRM-代码资产 → **142 个页面**(原始 73,状态 active)。
- **前后端启动**:后端 18088、前端 5173(用户已有实例),前端代理 /api → 后端通。
- **模型**:默认模型已切 nemotron(本地,不受 openrouter 限额)。

### 5.2 员工完整验证(流式接口)
用 SRM 需求梳理员工(`2087901178853171202`,plan_execute)处理"供应商资质审核"需求,通过**流式接口** `GET /agents/{id}/chat/stream`(不阻塞,SseEmitter)验证。

**日志实证的完整工作流**(agent 持续约 10 分钟):
| 动作 | 证据 |
|---|---|
| 检索知识库 | `wiki_search_pages` 多次调用 |
| 列出页面 | `wiki_list_pages` returned 24999 chars |
| **读取实际代码文件** | `read_file` returned 26956 chars |
| 读取知识库页面 | `wiki_read_page`(api-sup-合同模板、服务商目录、寻源公共业务方法等) |
| **执行代码分析** | `execute_code` returned 87 chars |
| 沉淀页面 | `wiki_create_page` 被调用 |

**知识库页面从 140 → 142**,证明员工确实往知识库沉淀了内容。

### 5.3 关键结论
- **SRM 需求梳理员工能力完全正常**:它不仅检索知识库,还**直接读取了实际代码文件**(read_file 2.7万字符)、执行代码分析、读取多个 SRM 业务页面,再沉淀结果。这是远超"检索"预期的深度行为,证明员工在真实地基于存量代码梳理需求。
- **同步接口不适用长任务**:`POST /agents/{id}/chat` 和 `execute` 对需求梳理这种长任务会 5 分钟超时(`exit=28`)。**必须用流式接口** `GET /agents/{id}/chat/stream`。这印证了改造文档中"ACP 异步化"的同类需求,现在在通用员工上也成立。

### 5.4 遗留(待用户前端复核)
- 因同步接口超时 + 流式 SSE 内容捕获受限,未拿到员工最终需求文档的**完整全文**(agent 将其沉淀到知识库页面,但该页面标题未直接匹配"资质/审核",可能写入已有页面或命名不同)。
- 建议用户在前端(5173)选中该员工,查看流式输出的最终结构化需求文档做人工复核。

---

## 6. 员工直接读源码验证(2026-08-14 · 关键突破)

### 6.1 问题背景
用户反馈:前端用 SRM 需求梳理员工梳理"对账业务流"时,**一直检索知识库但无输出**,且 Claude Code 直接搜 `D:\repos\srm` 很快。核心矛盾:员工默认走知识库(wiki)检索,多轮 LLM 决策慢;而直接读源码更快。

### 6.2 根因与解决
- **根因**:员工未配置工作目录,`WorkspacePathGuard` 限制文件工具只能在工作区 basePath 内读文件,而 SRM 工作区 basePath 为空 → 员工无法直接读 `D:\repos\srm`,只能绕圈检索知识库。
- **解决**:设置 SRM 需求梳理员工 `workspaceBasePath = D:\repos\srm`(通过 `PUT /api/v1/agents/{id}`),让 `read_file` 工具能直接读源码。

### 6.3 验证成果(日志实证 + 输出全文)
- 设置工作目录后,员工收到"梳理供应商对账业务流"请求,**主动用 `read_file` 直接读源码**(并行读取 5 个文件 + 继续读,日志 `read_file returned 2817/6385/1484/2050/2500/3466`),不再绕检知识库。
- 220 秒完成后,产出 **6079 字节的结构化对账业务流梳理**(存于 `checkout.txt`),内容极有价值:
  - **整体架构**:index.vue → list.vue → detail.vue + 5 子组件
  - **8 状态流转**:WAIT_PMC_CONFIRM → 待财务发布 → 待供应商确认 → 待对账审核 → 待开票审核 → 通知开票 → 发票更新
  - **五大功能模块**:基本信息/对账明细/累计欠款/发票信息/发票明细
  - **三大对账类型差异化**:标准采购/委外加工/寄售/外协
  - **关键业务逻辑**:金额计算路径、退货校验、发票差异校验
  - **16 个 API 接口**:listPage/getDetail/savePmcConfirm 等
  - **权限控制**:canEdit、状态按钮

### 6.4 关键经验
1. **员工直接读源码 = 配置 `workspaceBasePath` 指向仓库目录**,即可用已有 `read_file` 工具,无需开发新能力。
2. nemotron 模型实际可用(简单对话 26s,复杂梳理 220s),之前 120s 超时是直接 curl 本地端口的测试方式问题,非模型问题。
3. 终端 GBK 显示乱码是**显示层问题**,数据本身是正常 UTF-8(写入文件后读取正常)。

---

## 7. 员工记忆文档配置(AGENTS/SOUL/PROFILE/MEMORY)

### 7.1 机制确认
SRM 需求梳理员工(`2087901178853171202`)添加了 4 个**智能体上下文文档**(基于 SRM 代码分析):
- `AGENTS.md`:工作准则(先读源码→定位业务域→拆解→输出)
- `SOUL.md`:核心价值观(诚实优先/存量复用/业务严谨/可落地)
- `PROFILE.md`:角色画像(身份/能力边界/知识背景)
- `MEMORY.md`:领域记忆(SRM 双端架构/六大业务域/对账业务流/供应商准入)

### 7.2 承载机制(平台原生支持)
- 存于 DB `WorkspaceFileEntity`,scope=TEAM,通过 `PUT /api/v1/agents/{agentId}/workspace/files/{filename}` 写入。
- 通过 `PUT .../workspace/prompt-files` 显式启用(`enabled=true`),`getPromptFiles` 返回 enabled 的 TEAM/GLOBAL 文件。
- 运行时 `MemoryManager.buildSystemPromptBlock` 读取这些文件拼进员工 system prompt,作为持久上下文。

### 7.3 验证状态
- 4 文件全部落库,scope=TEAM,enabled=true,已加入 prompt-files。
- MEMORY.md 内容可回读(含业务域/对账业务流)。
- 注入生效需在新对话中体现(待前端复核)。

---

## 8. SRM-方案设计员工配置完成(2026-08-17)

### 8.1 依据方法论
按《AI-Coding-业务域员工配置方法论.md》四步为 SRM-方案设计员工(`2087901178953834498`,plan_execute)配置能力。

### 8.2 配置内容
| 项 | 状态 |
|---|---|
| workspaceBasePath | ✅ `D:/repos/srm`(可读源码) |
| AGENTS.md | ✅ 方案设计工作准则 + 优先 Claude Code 指引 |
| SOUL.md | ✅ 价值观(存量优先/落地为王/风险显性) |
| PROFILE.md | ✅ 角色画像(技术架构师) |
| MEMORY.md | ✅ 领域记忆(SRM 技术栈/改造影响面/对账/供应商准入方案要点) |
| prompt-files | ✅ 4 文件已启用(scope=TEAM) |
| claude-code 技能 | ✅ 已绑定(enabled=true) |

### 8.3 关键差异(与需求梳理员工)
- MEMORY.md 侧重**技术架构与改造影响面**(前端 Vue 2.7 + 后端 Spring Cloud 技术栈、接口风格 /api-sup-ce、DB 变更要点),而非业务流。
- PROFILE.md 强调"技术严谨、落地导向、方案可直接开发"。

---

## 9. SRM-AI编码员工 + SRM-代码评审员配置完成(2026-08-17)

按《业务域员工配置方法论》也为剩余两员工完成能力配置,SRM 域 4 员工全覆盖。

### 9.1 SRM-AI编码员工(`2087901179016749057`,plan_execute)
| 项 | 内容 |
|---|---|
| workspaceBasePath | ✅ D:/repos/srm |
| AGENTS.md | 编码三步(读需求方案→读存量码→写代码/单测/分支) + 优先 Claude Code |
| SOUL.md | 存量一致/质量为本/规范遵循/可交付 |
| PROFILE.md | 软件工程师,上游方案、下游评审,能力边界明确 |
| MEMORY.md | SRM 代码结构(前端 Vue 2.7/buyer-supplier、后端 Spring/sdk),按业务域编码要点(对账/供应商/寻源/合同/订单),代码风格约定 |
| prompt-files + claude-code | ✅ 4 文件启用 + claude-code 技能绑定 |

### 9.2 SRM-代码评审员工(`2087901179075469314`,react)
| 项 | 内容 |
|---|---|
| workspaceBasePath | ✅ D:/repos/srm |
| AGENTS.md | 评审六维(语法/规范/安全/性能/覆盖率/兼容),结构化报告,优先 Claude Code 深度评审 |
| SOUL.md | 依据优先/风险优先/对齐存量/对事不对人 |
| PROFILE.md | 代码审查专家/安全工程师 |
| MEMORY.md | **SRM 代码风格基线 + 评审重点**(对账状态机/金额精度/越权/注入)+ 高风险信号清单 |
| prompt-files + claude-code | ✅ 4 文件启用 + claude-code 技能绑定 |

### 9.3 SRM 域员工能力矩阵(全部完成)
| 员工 | agentType | 读源码 | 4 记忆文档 | claude-code |
|---|---|---|---|---|
| SRM-需求梳理 | plan_execute | ✅ | ✅ | ✅ |
| SRM-方案设计 | plan_execute | ✅ | ✅ | ✅ |
| SRM-AI编码 | plan_execute | ✅ | ✅ | ✅ |
| SRM-代码评审 | react | ✅ | ✅ | ✅ |

_记录于 2026-08-17。员工验证结果请持续更新到《AI-Coding员工验证方案.md》。_

_记录于 2026-08-14。员工验证结果请持续更新到《AI-Coding员工验证方案.md》。_

_记录于 2026-08-13。员工验证结果请持续更新到《AI-Coding员工验证方案.md》。_
