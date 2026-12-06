# AI Coding 研发平台 · 业务域员工配置方法论

> 日期: 2026-08-14
> 来源: Demo 域需求梳理员工完整配置实践
> 目标: 沉淀"为业务域员工完成能力配置"的可复用方法论,用于 Demo 其他员工(Demo-方案设计/Demo-AI编码/Demo-代码评审)及后续 其他业务域 域

---

## 一、方法论全景

为业务域员工配置"读源码 + 领域记忆 + Claude Code 委派"能力,分 4 步:

```
① 工作区(workspaceBasePath)  → 员工能直接读源码
② 领域记忆(4 个 md 文档)     → 员工懂业务域
③ 上下文启用(prompt-files)    → 记忆真正进 system prompt
④ Claude Code 委派           → 复杂分析优先交给 Claude Code
```

---

## 二、详细步骤

### 第 1 步:设置工作区路径(员工能读源码)

**目的**:员工用 `read_file` 直接读业务域代码,而不是绕圈检索知识库。

**操作**:`PUT /api/v1/agents/{agentId}` ,设置 `workspaceBasePath` 指向代码仓库目录。

```bash
curl -X PUT http://localhost:18088/api/v1/agents/{agentId} \
  -H "Authorization: Bearer $TOKEN" -H "X-Workspace-Id: {workspaceId}" \
  -H 'Content-Type: application/json' \
  --data-binary @请求体.json   # body 含完整 AgentEntity + workspaceBasePath
```

**原理**:`read_file` 工具经 `WorkspacePathGuard.validatePath` 校验,只能读工作区 basePath 及其子目录。设置后员工才能读仓库源码。

**验证**:日志出现 `Tool read_file returned N chars`。

### 第 2 步:写领域记忆文档(4 个 md)

**目的**:给员工注入业务域知识(人设/价值观/画像/领域记忆)。平台原生支持,存 `WorkspaceFileEntity`(scope=TEAM)。

| 文档 | 内容 | 来源 |
|---|---|---|
| `AGENTS.md` | 工作准则 + 分析方式优先级 | 岗位职责 + 平台机制 |
| `SOUL.md` | 核心价值观 + 质量红线 | 岗位价值 |
| `PROFILE.md` | 角色画像 + 能力边界 | 岗位定位 |
| `MEMORY.md` | **领域记忆**(业务域/模块/业务流) | **代码分析(核心)** |

**MEMORY.md 是灵魂**,必须基于代码真实分析:
- 双端/分层架构
- 业务域清单 + 对应代码模块名(逐一验证存在)
- 核心业务流(状态机/类型/关键逻辑/接口)

**写入**:`PUT /api/v1/agents/{agentId}/workspace/files/{filename}.md`,body `{"content": "..."}`。

**注意**:内容含中文,必须用 `--data-binary @file` 传 UTF-8 文件,避免终端编码导致 500。

### 第 3 步:启用上下文(prompt-files)

**目的**:让记忆文档真正注入员工的 system prompt(运行时 `MemoryManager.buildSystemPromptBlock` 读取)。

**操作**:`PUT /api/v1/agents/{agentId}/workspace/prompt-files`,body `{"files": ["AGENTS.md","SOUL.md","PROFILE.md","MEMORY.md"]}`。

**验证**:`GET .../workspace/files` 应见 scope=TEAM/enabled=true;`GET .../workspace/prompt-files` 返回四文件名。

### 第 4 步:Claude Code 委派(可选增强)

**目的**:复杂代码分析优先交给 Claude Code(能力更强),而非主脑自行判断。

**前提**:员工已绑定 claude-code ACP 虚拟 skill(见 `AGENTS.md` 参考资料),且 endpoint `enabled=true`。

**操作**:在 `AGENTS.md` 的「分析方式优先级」写:
```
1. 优先委派 Claude Code:涉及梳理业务流/理解复杂代码时,优先调用 acp_claude_code_prompt 工具委派给 Claude Code
2. 自行 read_file 补充
3. 知识库检索兜底
```

**验证**:日志出现 `[ToolExecutor] Executing tool: acp_claude_code_prompt with args`。

**已知限制**:主脑(如 nemotron)可能不 100% 遵循"优先 claude-code",且主脑中转使委派变慢。

---

## 三、关键经验与排障

| 现象 | 根因 | 解决 |
|---|---|---|
| 员工"一直搜知识库没结果" | 无 workspaceBasePath,read_file 被 guard 挡,只能绕知识库 | 设 workspaceBasePath |
| `Invalid UTF-8 start byte` 500 | 终端(Windows)中文编码问题 | `--data-binary @file` + python 写 UTF-8 |
| 终端中文乱码 | GBK 显示问题 | 数据是 UTF-8,写文件后读取即正常 |
| **员工输出含 (U+FFFD)** | **主脑模型(nemotron)中文生成缺陷** | 换用中文好的主脑模型,非平台问题 |
| 对话时 agent RUNNING 无进展 10 分钟+ | plan_execute 长任务每轮调 LLM + 本地慢模型 | 长任务用流式接口 `GET /agents/{id}/chat/stream`,不用同步 |
| 记忆文档写了但没生效 | prompt-files 没启用 | 调 setPromptFiles 显式启用 |

---

## 四、一份给后用的清单(checklist)

建每个员工时按此清单打勾:
- [ ] 1. 确认 agentId(work space 所属)
- [ ] 2. `workspaceBasePath` 指向域代码仓库(幂等:已有则确认)
- [ ] 3. 写 AGENTS.md(Demo 岗位职责 + 优先 Claude Code 指引)
- [ ] 4. 写 SOUL.md(价值观)
- [ ] 5. 写 PROFILE.md(角色/能力边界)
- [ ] 6. 写 MEMORY.md(基于代码分析的领域记忆)
- [ ] 7. prompt-files 启用 4 文件
- [ ] 8. 验证:文件列表 + prompt-files + 一次对话(日志看 read_file / acp_claude_code_prompt)
- [ ] 9. (可选)绑定 claude-code ACP 技能

---

## 五、"必须结合本工作区"的执行要点

方法论不是纸上谈兵,每一步都通过 **`http://localhost:18088` 后端 API 实际操作本工作区(workspaceId <workspace-id>)**:
- Agent 管理:工作区员工列表(带 `X-Workspace-Id: <workspace-id>`)
- 记忆文档:工作区文件(agent workspace files)
- 验证:`read_file`/`acp_claude_code_prompt` 日志实证

---

_记录于 2026-08-14。后续员工配置详见《demo-domain-validation.md》。_
