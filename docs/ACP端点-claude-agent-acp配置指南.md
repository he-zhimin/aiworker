# ACP 端点 `claude-code` 配置指南（claude-agent-acp）

> 适用范围：把 Claude Code 通过 Agent Client Protocol（ACP）接进 AIWorker（`acp_claude-code_prompt`）。
> 本文是运维/排障向文档，接口与 CRUD 细节以 `aiworker-server/src/main/resources/docs/zh/acp.md` 为准。
>
> **核心结论：正确的配置由两层组成，缺一不可**
> 1. **AIWorker 端点行** —— `command` + `args` + `env` 等字段填对；
> 2. **本机 npx 运行环境健康** —— AIWorker 实际执行的是 `npx`，Windows 下 npx 先按 bin 命令名查 PATH 里的 shim，**残留的孤儿 shim 会把调用劫持到不存在的包上**，表现为进程秒退、无任何 ACP 响应。这是"Initialize failed: ACP process exited before responding"最常见的原因。
>
> **⚠️ 2026-12 包名变更（升级 Claude 后报错的首要原因）**：上游包已从 `@zed-industries/claude-agent-acp`（npm 已废弃、停更 0.23.1）**更名为 `@agentclientprotocol/claude-agent-acp`**（活跃，latest 0.115.1；同一项目、同一作者 "Zed Industries"）。本仓库 V227 迁移已把内置端点行 `args` 指向新包。**不要**再装回旧包名——`npx -y @agentclientprotocol/claude-agent-acp` 在只装了新包的机器上解析不到，子进程秒退，即报 "ACP process exited before responding"。

---

## 第 1 部分：AIWorker 端点的正确配置

### 1.1 推荐取值（内置行，随 V68 迁移出厂）

| 字段 | 正确值 | 说明 |
|---|---|---|
| Slug / Name | `claude-code` | 内置行锁定，不可改 |
| Display name | `Claude Code` | 展示用 |
| Command | `npx` | 内置行锁定，不可改；子进程 PATH 由 `AcpStdioClient` 自动补齐常见 Node 目录 |
| Args（JSON 数组） | `["-y","@agentclientprotocol/claude-agent-acp"]` | `-y` 免交互；包名必须是 `@agentclientprotocol/claude-agent-acp`（旧名 `@zed-industries/...` 已废弃，见顶部⚠️） |
| Env（JSON 对象） | `{}`（本机复用登录态）或 `{"ANTHROPIC_API_KEY":"sk-ant-..."}`（显式密钥） | **追加合并**进子进程环境（同名覆盖），不会清空其它变量；UI 会把 `*API_KEY*` 等值打码 |
| Tool parse mode | `update_detail` | 内置行默认 |
| Trusted | `true` | 自动放行上游 `session/request_permission`；非交互场景可 `false`（一律拒绝） |
| Enabled | `true` | 出厂默认 `false`，装好环境后手动打开 |
| Workspace | 1 | 默认绑定；`session/new` 的 cwd 优先取该工作空间的 `base_path` |

### 1.2 正确启用动作

1. 按第 2 部分装好/修好本机环境；
2. `设置 → ACP 端点` → 找到 `claude-code` 行 → 开启 **Enabled**；
3. 点 **Test**。成功：`last_status = OK`，返回 `agentInfo: @agentclientprotocol/claude-agent-acp`；
4. 之后数字员工通过工具 `acp_claude-code_prompt` 调用，技能目录自动出现「Claude Code」卡片。

### 1.3 内置行写保护

内置行不能改 slug / command / 删除。要改运行参数（例如换一个版本的 ACP 包、加代理），**新建自定义端点**：

```bash
curl -X POST http://localhost:18088/api/v1/acp/endpoints \
  -H "Content-Type: application/json" -H "Authorization: Bearer <token>" \
  -d '{
    "name": "claude-code-v2",
    "displayName": "Claude Code (自定义)",
    "description": "换二进制路径的示例",
    "command": "node",
    "argsJson": "[\"<node-install-dir>/node_modules/@agentclientprotocol/claude-agent-acp/dist/index.js\"]",
    "envJson": "{}",
    "toolParseMode": "call_detail",
    "trusted": true,
    "enabled": true
  }'
```

> 上例 `command: node` 直接跑包入口，完全绕开 npx/shim 两层解析——**最稳，但路径是机器私有的**，只适合单机运维，不适合下发到别的机器。

---

## 第 2 部分：本机环境先决条件（90% 的问题在这里）

### 2.1 必须有的东西

| 项 | 检查命令 | 说明 |
|---|---|---|
| Node + npx | `node --version && npx --version` | 本机 v22.22.3 / npx 10.9.8 实测可用；无 engines 限制 |
| npx 可被 JVM 找到 | `where npx` | 路径应在 `PATH`；`AcpStdioClient` 会自动补常见 Node 目录，nvm-windows 下 nodejs 目录在 PATH 里即可 |
| ACP 包可执行 | `npx -y @agentclientprotocol/claude-agent-acp` | 手动跑通一份（见 2.3），再让 AIWorker 用 |
| 认证可达 | 见第 3 部分 | 本机 Claude Code 登录态可复用，或显式配 `ANTHROPIC_API_KEY` |

### 2.2 ⚠️ Windows 特有的大坑：npx bin shim 被孤儿文件劫持（本次事故根因）

**现象**：测试返回
```json
{ "status": "ERROR", "error": "Initialize failed: ACP process exited before responding", "elapsedMs": "9131" }
```
后端日志里没有更多信息（子进程 stderr 只进 debug 日志）。真正的报错在子进程内——手动跑同一命令即可看到：

```
Error: Cannot find module '...\node_modules\@agentclientprotocol\claude-agent-acp\dist\index.js'
```

**发生机制**：npm 全局安装一个带 bin 的包时，会在 Node 前缀目录（nvm-windows 就是 `<nvm>\nodejs\`，同时也是全局 bin 目录）生成 `claude-agent-acp.cmd/.ps1/sh` 三个 shim。Windows 上 `npx @zed-industries/claude-agent-acp` **先按 bin 命令名 `claude-agent-acp` 在 PATH 里找可执行文件**，而不是直接读包清单——只要目录里残留一个指向**已卸载/不存在的包**的孤儿 shim，npx 就会执行它 → `MODULE_NOT_FOUND` → 进程 1 秒内静默退出 → ACP 读到 EOF → 报上面的错。

**排查命令（按序执行）**：
```bash
# 1) 手动复现，直接看真实报错（stderr 可见）
npx -y @agentclientprotocol/claude-agent-acp

# 2) 看全局装了哪些 ACP 包
npm ls -g | grep acp

# 3) 看 nodejs 根目录是否存在同名 shim（孤儿就长这样）
ls "<node-install-dir>" | grep claude-agent-acp

# 4) 若有 shim，读出它指向的模块路径，确认目标包是否还在
type "<node-install-dir>\claude-agent-acp.cmd"
#   正常应指向 @zed-industries\claude-agent-acp\dist\index.js
#   若指向 @agentclientprotocol\... 且全局无此包 => 孤儿，删掉
```

**修复**（二选一，都验证过）：
```bash
# 方案 A：删掉孤儿 shim（npm 自动生成的链接，删了安全；任何全局重装都会重建）
rm "<node-install-dir>\claude-agent-acp" \
   "<node-install-dir>\claude-agent-acp.cmd" \
   "<node-install-dir>\claude-agent-acp.ps1"

# 方案 B：重装全局包，让 npm 重建正确 shim（顺带把依赖补齐）
npm install -g @agentclientprotocol/claude-agent-acp
```

> 本机已于 2026-08-27 按方案 A 修复，删除的是指向 `@agentclientprotocol\claude-agent-acp`（已不存在的包）的 3 个孤儿 shim。**无需重启 AIWorker 后端**，下次 Test 即生效。

**预防规则**：
- 卸载全局包一律用 `npm uninstall -g <pkg>`，它会同步清 shim；不要手动删 node_modules 目录而不删 shim；
- 装/卸过全局包后，先手动 `npx -y @agentclientprotocol/claude-agent-acp` 自检，再点 AIWorker 的 Test；
- 全局安装结构有疑问时，`npm ls -g` 看到的才能信，磁盘上孤儿 shim 不算。

### 2.3 冷启动预热（关系到超时）

`npx -y` 首次会解析 registry + 下载包 + SDK 冷启动，**首次 initialize 可能超过服务器 15 秒超时**（本机实测首次约 15.2s，暖机后约 8~9s）。

```bash
# 预热：手动跑一次，看到下面 initialize 响应 JSON 后 Ctrl-C 关掉即可
npx -y @agentclientprotocol/claude-agent-acp
```

---

## 第 3 部分：认证怎么工作（决定 Env 怎么填）

`@agentclientprotocol/claude-agent-acp`（原 `@zed-industries/claude-agent-acp` 更名而来）基于 Claude Agent SDK（TypeScript）构建，**不调用 `claude` CLI 二进制**，但复用同一套凭据。SDK 认证解析顺序（见 `AcpRuntimeSupport` 注释）：

> macOS 钥匙串 + `~/.claude/credentials.json`（即 `claude login` 的 OAuth 登录态）**优先于** 环境变量 `ANTHROPIC_API_KEY`。

由此两种合法配置：

### 3.1 零配置：复用本机 Claude Code 登录态（推荐本地开发）

- Env 留 `{}` 即可；
- 前提：这台机器上 `claude login` / `claude` 已成功登录；
- 本机现状即此模式：**不设 ANTHROPIC_API_KEY，initialize 照样返回完整能力 + 模型列表**（本会话实测）。

### 3.2 显式密钥：服务器 / CI / 多人共享（推荐生产）

- Env 填 `{"ANTHROPIC_API_KEY":"sk-ant-..."}`；
- **同时必须清掉 OAuth 登录态**，否则旧 token 会盖住你的密钥，且第三方进程拿订阅 OAuth token 调 API 会被拒 → 出现特征报错 `403 "Request not allowed"`：
  ```bash
  claude logout                                   # 或
  rm -f "$HOME/.claude/credentials.json"          # Windows
  ```
- 清完后重新 Test；测试面板若检测到"钥匙串劫持"会自动给出这条建议。

---

## 第 4 部分：正确配置的验证

### 4.1 界面验证

`设置 → ACP 端点 → claude-code → Test`：
- 期望 `status: OK`、`agentCapabilities` 非空、耗时≤15s；
- 任何 `ERROR` 都把 `error` 字段贴回来按第 5 部分定位。

### 4.2 命令行完整握手验证（与 AIWorker 行为一致）

```bash
cd /tmp && cat > acp_verify.js <<'EOF'
const { spawn } = require('child_process');
const c = spawn('npx', ['-y', '@agentclientprotocol/claude-agent-acp'], { stdio: ['pipe','pipe','pipe'] });
let buf = '';
c.stdout.on('data', d => {
  buf += d;
  // 日志逐行打出来
  console.log('STDOUT>', d.toString().trim().slice(0, 1200));
  // initialize 回复后补发 session/new
  if (buf.includes('"id":1') && buf.includes('"result"') && !c._sent) {
    c._sent = true;
    c.stdin.write(JSON.stringify({ jsonrpc:'2.0', id:2, method:'session/new',
      params:{ cwd:'<workspace-dir>', mcpServers:[] } }) + '\n');
  }
});
c.stderr.on('data', d => console.log('STDERR>', d.toString().trim().slice(0, 1200)));
c.on('exit', (code, sig) => { console.log('EXIT', code, sig); process.exit(0); });
setTimeout(() => { console.log('(60s 无输出——进程没应答，查第 2/3 部分)'); c.kill(); process.exit(1); }, 60000);
EOF
node acp_verify.js
```

健康的输出以这两行 JSON 为标志：
```json
{"jsonrpc":"2.0","id":1,"result":{"protocolVersion":1,"agentInfo":{"name":"@agentclientprotocol/claude-agent-acp","title":"Claude Agent","version":"0.106.0"}, ...}}
{"jsonrpc":"2.0","id":2,"result":{"sessionId":"<uuid>", ...}}
```

---

## 第 5 部分：常见错误速查

| 现象 | 直接原因 | 处理 |
|---|---|---|
| `Initialize failed: ACP process exited before responding` | 子进程秒退：多为孤儿 shim / `MODULE_NOT_FOUND`，或**请求了已废弃的旧包名 `@zed-industries/...`** | 走 **第 2.2 节** 排查 shim；并确认端点 args 已是 `@agentclientprotocol/claude-agent-acp`（V227 已迁移） |
| `Spawn failed: CreateProcess error=2` / `command not found` | `npx` 不在 JVM 的 PATH 里 | `where npx`；把 Node 目录加进 PATH，或 command 改绝对路径（`<node-install-dir>\npx.cmd`） |
| `ACP request timed out after 15000ms` | 冷启动首次超过 15s | 先手动预热（第 2.3 节）再重试；稳定超时则把 `AcpConnectionTester` 的 `INITIALIZE_TIMEOUT_MS` 提到 30s、`SESSION_NEW_TIMEOUT_MS` 提到 20s 后重新打包 |
| `session/new` 返回 `-32602 Invalid params` | `cwd` 缺失（仅涉及手工调 API 的场景；服务器自带默认值） | 手工调用时显式传 `cwd` 与 `mcpServers:[]` |
| 上游报 `403 "Request not allowed"` | 钥匙串/`~/.claude` 登录态劫持了密钥 | 走 **第 3.2 节**：`claude logout` 或删 `credentials.json` |
| `sessionWarning` 出现但 status 仍 OK | `session/new` 超时是 warning 不判错 | 属正常容错；连续出现则升超时 |
| Test 通过但技能页看不到工具 | `enabled` 为 false，或 `last_status` 非 OK | 打开 Enabled 后看技能目录刷新 |

### 5.1 服务器侧超时/吞吐参数（改代码前先了解）

| 参数 | 当前值 | 位置 |
|---|---|---|
| `initialize` 超时 | 15 s | `AcpConnectionTester.INITIALIZE_TIMEOUT_MS` |
| `session/new` 超时 | 10 s | `AcpConnectionTester.SESSION_NEW_TIMEOUT_MS` |
| `session/prompt` 往返 | 5 min | `AcpDelegationService` |
| stdio 单次缓冲上限 | 50 MiB（行级可改） | `aiworker_acp_endpoint.stdio_buffer_limit_bytes` |

---

## 附录：本机交付状态（2026-08-27）

- `node v22.23.2` / `npx 10.9.8` / 全局 `@agentclientprotocol/claude-agent-acp@0.106.0`
- 已删除 3 个孤儿 shim：`<nvm>\nodejs\claude-agent-acp` + `.cmd` + `.ps1`
- 完整握手验证通过：initialize ~8~9s，session/new ~9~10s，返回 `sessionId` 与模型列表
- 认证走 **3.1 零配置**（复用本机 Claude Code 登录态，无需 `ANTHROPIC_API_KEY`）

相关代码位置：`aiworker-server/.../acp/client/AcpStdioClient.java`、`acp/service/AcpConnectionTester.java`、`acp/service/AcpRuntimeSupport.java`、`acp/service/AcpEndpointService.java`；DB 迁移 `db/migration/{mysql,h2,kingbase}/V68__add_acp_endpoints.sql`。
