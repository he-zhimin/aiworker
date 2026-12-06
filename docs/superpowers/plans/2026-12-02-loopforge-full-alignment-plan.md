# LoopForge 完整对齐 Master Roadmap 与 Phase 0 实施计划

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 在保留 AIWorker 现有能力的前提下，分 Phase 补齐 LoopForge 的工程交付闭环；本文件先固定 Master Roadmap，并详细定义 Phase 0 的可执行步骤。

**Architecture:** Workflow 是确定性交付骨架，Agent Team 是 Workflow 节点内的动态协作层。每个 Phase 独立计划、独立测试、独立验收；后续 Phase 在进入时依据本 Roadmap 和设计文档生成详细计划。

**Tech Stack:** Java 21、Spring Boot 3.5.16、Spring AI 1.1.8、MyBatis-Plus、Flyway（H2/MySQL/Kingbase）、docker-java 3.4.2、JUnit 5、Mockito、Vue 3、TypeScript。

**Spec:** `docs/superpowers/specs/2026-12-02-loopforge-full-alignment-design.md`

## Global Constraints

- 使用 JDK 21：`D:\Software Install Package\Java\jdk-21`。
- Maven 必须串行执行，构建期间不修改源码。
- 报告真实 Maven 退出码，不使用 `mvn -q` 或管道掩盖失败。
- 不提交代码，除非用户明确要求。
- 不引入 Redis、Kafka、RabbitMQ、Elasticsearch 或向量数据库。
- 新迁移从 V203 开始，并提供 H2、MySQL、Kingbase 三个版本。
- 不修改已应用迁移。
- 新能力默认关闭或保持旧行为。
- 保留现有 API、SSE 事件名、渠道行为、审批和审计语义。
- 前端修改必须执行 `pnpm lint:check`、`pnpm test`、`pnpm build`。
- 数据库排查只读；修复交付脚本，不直接执行生产数据库写操作。

## Master Roadmap

| Phase | 交付物 | 依赖 | 验收门禁 |
|---|---|---|---|
| 0 | 沙箱基础修复、真实 Docker 冒烟、全量验证基线 | 无 | 构建成功；Docker 写文件/退出码/超时/清理/禁网通过 |
| 1 | DAG 执行内核、节点状态机、重试/返工、lease/fencing、事件日志、崩溃恢复 | 0 | 崩溃可恢复；旧执行者不能回写；并行结果确定 |
| 2 | Workspace、多仓库、文件产物、checkpoint、预览 | 1 | 产物可验证；checkpoint 可恢复；预览受权限控制 |
| 3 | 角色质量资产、hooks、loop policy、验证门禁 | 1、2 | 门禁可阻止发布；人工门禁可暂停恢复 |
| 4 | Agent Team 工作流节点、子代理 attempt、取消级联、统一审计 | 1、3 | Team 节点可重试且无重复副作用 |
| 5 | 需求聚合、多仓库、PR/MR、GitHub Issue、对话直接交付 | 2、4 | 多仓库交付与合入跟踪可用 |
| 6 | 工作区人类权限、沙箱信任模型、凭证隔离 | 2 | viewer 不可写；跨项目访问被拒绝 |
| 7 | 公共 operation catalog、MCP Server、认证转发 | 1、5、6 | REST/MCP 权限一致且全程审计 |
| 8 | 价格版本、金额成本、统一遥测、运行评估与建议回写 | 1、3、5 | 成本可追溯；建议可审计、可回滚 |
| 9 | Runner 注册、claim、heartbeat、control、远程 workspace | 2、6 | 远程任务可接管；断线不破坏状态 |
| 10 | 运行工作台、通知治理、安装升级、Local/CLI 生态 | 5、7、8 | 用户无需手工 SQL/API 完成完整交付 |

后续 Phase 在进入时创建 `docs/superpowers/plans/2026-12-02-loopforge-phase-N-*.md`，不在本文件使用模糊步骤。

## 实施状态

| Phase | 状态 | 证据 |
|---|---|---|
| 0 | 进行中（阻塞） | Docker CLI 不可用，真实镜像冒烟未执行；全量基线已通过 |
| 1 | 已完成 | `2026-12-02-loopforge-phase-1-dag-runtime.md` |
| 2 | 已完成 | `2026-12-03-loopforge-phase-2-workspace-artifacts.md` |
| 3 | 已完成 | `2026-12-03-loopforge-phase-3-quality-gates.md`（全量 5044 用例，退出码 0） |
| 4 | 已完成 | `2026-12-03-loopforge-phase-4-agent-team-nodes.md`（全量 5050 用例，退出码 0） |
| 5 | 已完成 | `2026-12-03-loopforge-phase-5-requirement-delivery.md`（全量 5076 用例，退出码 0） |
| 6 | 已完成 | `2026-12-03-loopforge-phase-6-trust-credentials.md`（全量 5116 用例，退出码 0） |
| 7 | 已完成 | `2026-12-03-loopforge-phase-7-operation-catalog-mcp.md`（全量 5159 用例，退出码 0） |
| 8 | 已完成 | `2026-12-03-loopforge-phase-8-cost-telemetry-evaluation.md`（全量 5219 用例，退出码 0） |
| 9 | 已完成 | `2026-12-03-loopforge-phase-9-runner-outbound.md`（全量 5259 用例，退出码 0） |
| 10 | 已完成 | `2026-12-03-loopforge-phase-10-workbench-productization.md`（全量 5302 用例，退出码 0；前端 lint/test/typecheck/build 全绿） |


---

## Phase 0：基础修复与验证基线

### Task 0.1：修复沙箱镜像启动契约

**Files:**
- Modify: `aiworker-server/src/main/resources/docker/sandbox/Dockerfile`

**Interfaces:**
- Consumes: Docker 镜像构建资源。
- Produces: 镜像默认 `CMD` 可由 docker-java `withCmd` 覆盖，不再叠加 ENTRYPOINT。

- [x] **Step 1: 修改 Dockerfile**

```dockerfile
FROM eclipse-temurin:21-jre

RUN groupadd --gid 10001 aiworker \
    && useradd --create-home --uid 10001 --gid 10001 aiworker
USER 10001:10001
WORKDIR /workspace
CMD ["sleep", "infinity"]
```

- [ ] **Step 2: 构建镜像**

```bash
docker build -t aiworker-sandbox:21 aiworker-server/src/main/resources/docker/sandbox
```

Expected: 构建成功。

- [ ] **Step 3: 验证启动契约**

由 Task 0.4 的真实 Docker 执行测试验证 `withCmd("sleep", "infinity")` 能覆盖镜像默认命令；不使用读取 Dockerfile 文本的脆弱测试。

### Task 0.2：按工作区 Owner 自动选择容器 UID/GID

**Files:**
- Create: `aiworker-server/src/main/java/com/aiworker/sandbox/SandboxUserResolver.java`
- Create: `aiworker-server/src/test/java/com/aiworker/sandbox/SandboxUserResolverTest.java`
- Modify: `aiworker-server/src/main/java/com/aiworker/sandbox/SandboxProperties.java`
- Modify: `aiworker-server/src/main/java/com/aiworker/sandbox/DockerSandboxService.java`
- Modify: `aiworker-server/src/main/resources/application.yml`
- Modify: `aiworker-server/src/test/java/com/aiworker/sandbox/DockerSandboxServiceTest.java`

**Interfaces:**
- Produces: `SandboxUserResolver.resolve(Path workspace, String configuredUser)`。
- Produces: 配置值 `auto` 时优先使用工作区 POSIX owner/group；不支持 POSIX 时回退 `10001:10001`。

- [x] **Step 1: 编写失败测试**

```java
package com.aiworker.sandbox;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SandboxUserResolverTest {
    @TempDir Path workspace;

    private final SandboxUserResolver resolver = new SandboxUserResolver();

    @Test
    void explicitUserWins() {
        assertEquals("1234:5678", resolver.resolve(workspace, "1234:5678"));
    }

    @Test
    void autoResolvesToNumericUserOrFallback() {
        assertTrue(resolver.resolve(workspace, "auto").matches("\\d+:\\d+"));
        assertEquals("10001:10001", resolver.resolve(workspace, ""));
    }
}
```

- [x] **Step 2: 运行测试确认失败**

```bash
JAVA_HOME="/d/Software Install Package/Java/jdk-21" mvn -B -ntp -pl aiworker-server -Dtest=SandboxUserResolverTest test
```

Expected: FAIL，因为 `SandboxUserResolver` 不存在。

- [x] **Step 3: 实现 Resolver**

```java
package com.aiworker.sandbox;

import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.Map;

public final class SandboxUserResolver {
    private static final String FALLBACK = "10001:10001";

    public String resolve(Path workspace, String configuredUser) {
        if (configuredUser != null && !configuredUser.isBlank()
                && !"auto".equalsIgnoreCase(configuredUser.trim())) {
            return configuredUser.trim();
        }
        if (workspace == null) return FALLBACK;
        try {
            Map<String, Object> attrs = Files.readAttributes(
                    workspace, "unix:*", LinkOption.NOFOLLOW_LINKS);
            Object uid = attrs.get("uid");
            Object gid = attrs.get("gid");
            if (uid instanceof Number && gid instanceof Number) {
                return uid + ":" + gid;
            }
        } catch (Exception ignored) {
            // Windows and non-POSIX file systems use the image fallback user.
        }
        return FALLBACK;
    }
}
```

- [x] **Step 4: 将 Resolver 接入 DockerSandboxService**

在 `DockerSandboxService` 增加字段：

```java
private final SandboxUserResolver userResolver = new SandboxUserResolver();
```

将：

```java
.withUser(properties.getUser())
```

改为：

```java
.withUser(userResolver.resolve(request.workingDirectory(), properties.getUser()))
```

- [x] **Step 5: 修改默认配置**

`SandboxProperties`：

```java
private String user = "auto";
```

`application.yml`：

```yaml
user: ${AIWORKER_SANDBOX_USER:auto}
```

- [x] **Step 6: 更新 DockerSandboxServiceTest**

在 `setUp()` 中显式固定用户，避免测试依赖平台 POSIX 支持：

```java
SandboxProperties properties = new SandboxProperties();
properties.setUser("10001:10001");
service = new DockerSandboxService(docker, properties);
```

- [x] **Step 7: 运行聚焦测试**

```bash
JAVA_HOME="/d/Software Install Package/Java/jdk-21" mvn -B -ntp -pl aiworker-server -Dtest=SandboxUserResolverTest,DockerSandboxServiceTest,SandboxWiringTest test
```

Expected: PASS。

### Task 0.3：关闭产物读取的祖先目录交换窗口

**Files:**
- Modify: `aiworker-server/src/main/java/com/aiworker/tool/document/WorkspaceArtifactSurfacer.java`
- Modify: `aiworker-server/src/test/java/com/aiworker/tool/document/WorkspaceArtifactSurfacerTest.java`

**Interfaces:**
- Produces: `readNoFollow(Path root, Path realRoot, Path path, int size)`。
- 行为：文件通道打开后、读取前再次验证根目录与所有祖先；验证失败立即关闭且不读取。

- [x] **Step 1: 编写失败测试**

```java
@Test
void rejectsFileWhenAncestorIsSwappedBeforeOpen() throws Exception {
    tmp = Files.createTempDirectory("artifacts-");
    Path artifactDir = Files.createDirectory(tmp.resolve("dir"));
    Path artifact = Files.writeString(artifactDir.resolve("secret.txt"), "safe");
    Path realRoot = tmp.toRealPath();
    FileChannel channel = FileChannel.open(artifact, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS);
    AtomicBoolean opened = new AtomicBoolean();

    try (MockedStatic<FileChannel> channels = mockStatic(FileChannel.class);
         MockedStatic<Files> files = mockStatic(Files.class, CALLS_REAL_METHODS)) {
        channels.when(() -> FileChannel.open(
                artifact, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS))
                .thenAnswer(invocation -> {
                    opened.set(true);
                    return channel;
                });
        files.when(() -> Files.isSymbolicLink(artifactDir))
                .thenAnswer(invocation -> opened.get());

        assertThrows(IOException.class,
                () -> WorkspaceArtifactSurfacer.readNoFollow(tmp, realRoot, artifact, 4));
        assertTrue(opened.get(), "test must exercise the file-open boundary");
    }
}
```

- [x] **Step 2: 运行测试确认失败**

```bash
JAVA_HOME="/d/Software Install Package/Java/jdk-21" mvn -B -ntp -pl aiworker-server -Dtest=WorkspaceArtifactSurfacerTest#rejectsFileWhenAncestorIsSwappedBeforeOpen test
```

Expected: 先因新签名不存在而编译失败；补齐签名但未增加打开后复检时，测试必须报“expected IOException but nothing was thrown”。

- [x] **Step 3: 修改读取逻辑**

将调用改为：

```java
: readNoFollow(workingDir, realRoot, p, (int) size);
```

将方法改为：

```java
static byte[] readNoFollow(Path root, Path realRoot, Path path, int size) throws Exception {
    try (FileChannel channel = FileChannel.open(path, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)) {
        // Revalidate after open: the channel pins the opened file, while this rejects an ancestor swapped before open.
        if (!isSafeArtifact(root, realRoot, path)) {
            throw new java.io.IOException("Artifact path changed while being opened");
        }
        if (channel.size() != size || size <= 0) {
            throw new java.io.IOException("Artifact changed while being read");
        }
        ByteBuffer buffer = ByteBuffer.allocate(size);
        while (buffer.hasRemaining()) {
            if (channel.read(buffer) < 0) {
                throw new java.io.IOException("Artifact changed while being read");
            }
        }
        return buffer.array();
    }
}
```

- [x] **Step 4: 运行产物测试**

```bash
JAVA_HOME="/d/Software Install Package/Java/jdk-21" mvn -B -ntp -pl aiworker-server -Dtest=WorkspaceArtifactSurfacerTest test
```

Expected: PASS。

### Task 0.4：真实 Docker 冒烟与全量验证

**Files:**
- Create: `aiworker-server/src/test/java/com/aiworker/sandbox/DockerSandboxIntegrationTest.java`

**Interfaces:**
- Consumes: 本机 Docker、`aiworker-sandbox:21` 镜像。
- Produces: 真实写文件、退出码、超时、禁网和清理验证；Docker 不可用时跳过。

- [x] **Step 1: 编写集成测试**

```java
package com.aiworker.sandbox;

import com.github.dockerjava.api.DockerClient;
import com.github.dockerjava.core.DefaultDockerClientConfig;
import com.github.dockerjava.core.DockerClientConfig;
import com.github.dockerjava.core.DockerClientImpl;
import com.github.dockerjava.httpclient5.ApacheDockerHttpClient;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DockerSandboxIntegrationTest {
    @TempDir Path workspace;

    @Test
    void executesWritesAndTimesOutInsideRealDocker() throws Exception {
        DockerClientConfig config = DefaultDockerClientConfig.createDefaultConfigBuilder().build();
        ApacheDockerHttpClient httpClient = new ApacheDockerHttpClient.Builder()
                .dockerHost(config.getDockerHost())
                .sslConfig(config.getSSLConfig())
                .connectionTimeout(Duration.ofSeconds(5))
                .responseTimeout(Duration.ofSeconds(30))
                .build();
        DockerClient docker = DockerClientImpl.getInstance(config, httpClient);
        try {
            Assumptions.assumeTrue(probe(docker), "Docker unavailable");
            SandboxProperties properties = new SandboxProperties();
            properties.setUser("auto");
            DockerSandboxService service = new DockerSandboxService(docker, properties);

            SandboxExecResult ok = service.execute(new SandboxExecRequest(
                    "printf ok > result.txt && printf done", workspace, 10,
                    256L * 1024 * 1024, 50_000, 128));
            assertEquals(0, ok.exitCode());
            assertEquals("done", ok.stdout().trim());
            assertEquals("ok", Files.readString(workspace.resolve("result.txt")));

            SandboxExecResult timeout = service.execute(new SandboxExecRequest(
                    "sleep 10", workspace, 1, 256L * 1024 * 1024, 50_000, 128));
            assertTrue(timeout.timedOut());
            assertEquals(-1, timeout.exitCode());
            assertFalse(hasSandboxContainers(docker));
        } finally {
            docker.close();
        }
    }

    private static boolean probe(DockerClient docker) {
        try {
            docker.pingCmd().exec();
            return true;
        } catch (RuntimeException e) {
            return false;
        }
    }

    private static boolean hasSandboxContainers(DockerClient docker) {
        try {
            return !docker.listContainersCmd()
                    .withLabelFilter(Map.of("aiworker.sandbox", "true"))
                    .exec().isEmpty();
        } catch (RuntimeException e) {
            return true;
        }
    }
}
```

Docker 探测失败时测试跳过；清理检查失败时返回 true，避免把 Docker 故障误报为容器已清理。

- [ ] **Step 2: 构建镜像并运行集成测试**

```bash
docker build -t aiworker-sandbox:21 aiworker-server/src/main/resources/docker/sandbox
JAVA_HOME="/d/Software Install Package/Java/jdk-21" mvn -B -ntp -pl aiworker-server -Dtest=DockerSandboxIntegrationTest test
```

Expected: PASS；Docker 不可用时 SKIP，且日志明确原因。

- [x] **Step 3: 运行聚焦回归**

```bash
JAVA_HOME="/d/Software Install Package/Java/jdk-21" mvn -B -ntp -pl aiworker-server -Dtest=SandboxUserResolverTest,DockerSandboxServiceTest,DockerSandboxIntegrationTest,SandboxWiringTest,WorkspaceArtifactSurfacerTest,ArtifactContractValidatorTest,WorkflowCompilerTest,WorkflowRunContextTest,WorkflowRunnerIntegrationTest test
```

Expected: 0 failures，0 errors。

- [ ] **Step 4: 停止旧服务后运行全量验证**

先确认占用 jar 的进程已停止，再执行：

```bash
JAVA_HOME="/d/Software Install Package/Java/jdk-21" mvn -B -ntp verify; code=$?; echo "MAVEN_EXIT_CODE=$code"; exit $code
```

Expected: `BUILD SUCCESS`，真实退出码 0。

备注（2026-12-03）：全量 `mvn test` 已多轮通过（最近 Phase 10 回归 5302 用例、`MVN_EXIT=0`）；`mvn verify` 的 repackage 仍需停止占用目标 jar 的运行中服务，未获授权，故本步保持未勾选。

- [x] **Step 5: 更新 Phase 0 状态（真实 Docker 冒烟仍阻塞）**

只有真实 Docker 冒烟和全量 `verify` 都通过后，才能将 Phase 0 标记完成。

## Phase 0 执行记录（2026-12-02）

- Task 0.1：Dockerfile 已改为 `CMD`；本机未安装 Docker CLI，镜像构建与真实启动验证被环境阻塞。
- Task 0.2：`SandboxUserResolver` 已实现并接入；`SandboxUserResolverTest`、`DockerSandboxServiceTest`、`SandboxWiringTest` 共 8 个用例通过，真实 Maven 退出码 0。
- Task 0.3：确定性竞态测试先因签名缺失编译失败，再因缺少打开后复检而行为失败；修复后 `WorkspaceArtifactSurfacerTest` 4 个用例通过、1 个符号链接用例因 Windows 权限跳过，真实 Maven 退出码 0。
- Task 0.4：真实 Docker 集成测试已添加并通过编译；本机 Docker 不可用，测试按预期跳过 1 个用例。聚焦回归 35 个用例、0 失败、2 跳过，真实 Maven 退出码 0。
- 全量 `mvn test` 已启动；运行中的 AIWorker 进程仍持有目标 jar，`mvn verify` 的 repackage 可能需要用户停止服务后才能完成。

### 独立复核修正（2026-12-02，覆盖上文原始实现片段）

- 磁盘配额：Docker `DiskQuota` 不约束 `/workspace` bind mount，因此增加宿主侧执行前检查、50ms 轮询和命令退出码读取后的同步终检。遍历中非根路径的 `NoSuchFileException` 视为正常并发删除/重命名，其他 I/O 错误仍失败关闭。用户态轮询是尽力而为的防护，不构成文件系统级硬实时配额；严格上限仍需 Linux 文件系统/project quota 或独立挂载方案。
- UID/GID：显式 `root`、`0`、`000:000`、`0000`、`+0:10001` 均拒绝；`auto` 不会选择 UID 0，Windows/非 POSIX 回退 `10001:10001`。
- 产物读取：POSIX 路径改为 `MemberFileAccess.readExact`，通过 `SecureDirectoryStream` 逐级 `NOFOLLOW_LINKS` 打开目录并相对目录句柄读取固定 inode，不再依赖原路径重新解析。第二轮独立复核确认 Windows 硬链接 pin 仍无法抵御祖先目录反复交换，因此删除该回退并在 Windows 上明确失败关闭；自动产物下载需在支持 `SecureDirectoryStream` 的 Linux 环境运行，不能为兼容性降级为路径校验。新增确定性测试先复现旧逻辑未抛异常，再验证 Windows 失败关闭及不重新打开原路径。
- 异常处理：容器清理失败作为 suppressed 附在主执行异常上；无主异常时明确报告清理失败和 containerId。
- 第一轮修正的聚焦回归：`SandboxUserResolverTest,WorkspaceQuotaMonitorTest,DockerSandboxServiceTest,WorkspaceArtifactSurfacerTest` 共 21 个用例，0 失败、0 错误、1 个 Windows 符号链接权限用例跳过，真实 Maven 退出码 0。
- 第二轮 Windows 回退修正后的产物专项回归：`WorkspaceArtifactSurfacerTest` 5 个用例，0 失败、0 错误、2 个按平台预期跳过，真实 Maven 退出码 0。
- Windows 回退删除后的最终完整 Phase 0 聚焦回归：45 个用例，0 失败、0 错误、3 个跳过（真实 Docker 1 个、Windows 平台预期 2 个），真实 Maven 退出码 0。
- 上一轮完整 `mvn test` 因源码仍需修复而由本会话主动停止，结果不计为通过；最终完整测试必须在修正后重新串行执行。
- Phase 0 验收门禁仍未满足：本机 Docker CLI 不可用，真实镜像构建/冒烟未执行；运行中的 AIWorker PID 47572 仍持有目标 jar，未获授权停止服务。
