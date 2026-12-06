# LoopForge 对齐 Phase 2：Workspace、产物、Checkpoint 与预览 实施计划

> **For agentic workers:** REQUIRED SUB-SKILL: 使用 superpowers:executing-plans 逐任务执行；每个 Step 用 `- [ ]` 跟踪。禁止在 Maven 构建期间改源码。

**Goal:** 在每个 Workflow 运行下建立可恢复的文件系统 workspace，把节点产物变成可校验、可查询的资产，并补齐 checkpoint、保留期回收、多仓库 checkout 与受控静态预览。

**Architecture:** 以 `RunWorkspaceService` 作为唯一的 run 目录入口（`{root}/{workspaceId}/{runId}`），脚本节点、产物收集、checkpoint、预览、仓库 checkout 全部经由它取路径，禁止各自拼路径。产物校验发生在节点 `SUCCEEDED` 之后、落库之前；checkpoint 在 pause/成功后按配置复制；回收与预览过期由独立调度器执行，均 fail-closed。

**Tech Stack:** Java 21、Spring Boot 3.5.16、MyBatis-Plus、Flyway（H2/MySQL/Kingbase）、JUnit 5、Mockito、JDK 21 虚拟线程、git CLI。

**Spec:** `docs/superpowers/specs/2026-12-02-loopforge-full-alignment-design.md` 第 4.4、5.3、6/Phase 2 节。

**Master Roadmap:** `docs/superpowers/plans/2026-12-02-loopforge-full-alignment-plan.md`。

## Global Constraints

- 使用 JDK 21：`D:\Software Install Package\Java\jdk-21`。
- Maven 串行；构建期间不修改源码。
- 报告真实 Maven 退出码，不使用 `mvn -q` 或管道掩盖失败。
- 不提交代码，除非用户明确要求。
- 不引入 Redis/Kafka/ES/向量数据库。
- 新迁移从 **V210** 开始（V205 已缺号，不得复用），H2/MySQL/Kingbase 三库同时提供。
- 新能力默认关闭或保持旧行为；DAG v2 自身默认关闭。
- 所有路径操作必须 `toRealPath()` 后校验 containment，禁止跟随符号链接写出根目录。
- 产物、checkpoint、预览查询一律带 `workspaceId`；跨租户 ID 返回 404。
- 前端不在本 Phase 范围内。
- 数据库排查只读；修复交付脚本，不直接改生产库。

## 现状事实（2026-12-03 调研）

- `WorkflowRunContext` 只有 `workspaceId/runId`，无文件系统路径；DAG 运行不创建目录。
- `ScriptWorkflowAdapter` 自建 `{run-workspace-root}/{workspaceId}/{runId}` 并 `toRealPath` 校验，是全仓唯一 run 目录实现，但与其他节点不共享。
- `ArtifactContract(contentType, requiredFields, maxBytes)` 与 `ArtifactContractValidator` 已存在，validator **零运行时调用方**；`WorkspaceArtifactSurfacer` 只做聊天文件展示，无 sha256/manifest/required。
- 无 checkpoint/restore、无空闲回收、无多仓库 checkout、无 git 凭据隔离、无静态预览。
- 三库最高版本 V209；无 Testcontainers，Docker 测试用 `Assumptions` 跳过。

---

### Task 1：RunWorkspaceService 统一 run 目录

**Files:**
- Create: `aiworker-server/src/main/java/com/aiworker/workflow/runtime/RunWorkspaceService.java`
- Modify: `aiworker-server/src/main/java/com/aiworker/workflow/runtime/ScriptWorkflowAdapter.java`
- Modify: `aiworker-server/src/main/resources/application.yml`
- Test: `aiworker-server/src/test/java/com/aiworker/workflow/runtime/RunWorkspaceServiceTest.java`
- Test: `aiworker-server/src/test/java/com/aiworker/workflow/runtime/DagBuiltInAdaptersTest.java`（回归）

**Interfaces:**
- Produces: `RunWorkspaceService.ensure(long workspaceId, long runId): Path` — 幂等创建并返回 real path。
- Produces: `RunWorkspaceService.resolveExisting(long workspaceId, long runId): Path` — 不存在抛 `IllegalStateException`。
- Produces: `RunWorkspaceService.delete(long workspaceId, long runId): void` — 只删该 run 目录，不跟随链接。
- Produces: `RunWorkspaceService.enabled(): boolean`；关闭时 `ensure` fail-closed。
- Produces: `ScriptWorkflowAdapter` 新构造器 `(SandboxService, RunWorkspaceService, SandboxProperties, int, ObjectMapper)`；旧三参构造器保留并委托默认 root。

- [x] **Step 1：编写失败测试**

```java
package com.aiworker.workflow.runtime;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class RunWorkspaceServiceTest {
    @TempDir Path root;

    @Test
    void ensureCreatesWorkspaceScopedRunDirectoryIdempotently() throws Exception {
        RunWorkspaceService service = new RunWorkspaceService(root.toString(), true);
        Path first = service.ensure(9L, 77L);
        Path second = service.ensure(9L, 77L);
        assertEquals(first, second);
        assertTrue(Files.isDirectory(first));
        assertEquals(root.toRealPath().resolve("9").resolve("77"), first);
    }

    @Test
    void nonPositiveIdsAreRejected() {
        RunWorkspaceService service = new RunWorkspaceService(root.toString(), true);
        assertThrows(IllegalArgumentException.class, () -> service.ensure(0L, 1L));
        assertThrows(IllegalArgumentException.class, () -> service.ensure(1L, 0L));
    }

    @Test
    void disabledWorkspaceFailsClosed() {
        RunWorkspaceService service = new RunWorkspaceService(root.toString(), false);
        assertThrows(IllegalStateException.class, () -> service.ensure(1L, 2L));
    }

    @Test
    void deleteRemovesOnlyTheRequestedRun() throws Exception {
        RunWorkspaceService service = new RunWorkspaceService(root.toString(), true);
        Path keep = service.ensure(9L, 1L);
        Path remove = service.ensure(9L, 2L);
        Files.writeString(keep.resolve("keep.txt"), "keep");
        Files.writeString(remove.resolve("drop.txt"), "drop");

        service.delete(9L, 2L);

        assertTrue(Files.exists(keep.resolve("keep.txt")));
        assertFalse(Files.exists(remove));
        service.delete(9L, 2L); // idempotent
    }

    @Test
    void symlinkedRunDirectoryIsRejected() throws Exception {
        Path outside = Files.createDirectories(root.getParent().resolve("outside-" + System.nanoTime()));
        Path wsDir = Files.createDirectories(root.resolve("9"));
        try {
            Files.createSymbolicLink(wsDir.resolve("77"), outside);
        } catch (Exception e) {
            Assumptions.assumeTrue(false, "symlink not permitted: " + e.getMessage());
        }
        RunWorkspaceService service = new RunWorkspaceService(root.toString(), true);
        assertThrows(IllegalStateException.class, () -> service.ensure(9L, 77L));
    }
}
```

- [x] **Step 2：运行并确认失败**

Run: `JAVA_HOME="/d/Software Install Package/Java/jdk-21" mvn -pl aiworker-server -Dtest=RunWorkspaceServiceTest test -B`

Expected: 编译失败，缺少 `RunWorkspaceService`。

- [x] **Step 3：实现 RunWorkspaceService**

```java
package com.aiworker.workflow.runtime;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;

@Service
public class RunWorkspaceService {

    private static final Logger log = LoggerFactory.getLogger(RunWorkspaceService.class);

    private final Path root;
    private final boolean enabled;

    public RunWorkspaceService(
            @Value("${aiworker.workflow.run-workspace.root:${java.io.tmpdir}/aiworker-runs}") String root,
            @Value("${aiworker.workflow.run-workspace.enabled:true}") boolean enabled) {
        this.root = Path.of(root).toAbsolutePath().normalize();
        this.enabled = enabled;
    }

    public boolean enabled() {
        return enabled;
    }

    public Path ensure(long workspaceId, long runId) {
        requireEnabled();
        requirePositive(workspaceId, "workspaceId");
        requirePositive(runId, "runId");
        try {
            Path realRoot = Files.createDirectories(root).toRealPath();
            Path realWs = Files.createDirectories(realRoot.resolve(Long.toString(workspaceId))).toRealPath();
            if (!realWs.startsWith(realRoot) || !realWs.getParent().equals(realRoot)) {
                throw new IllegalStateException("run workspace escapes root: " + realWs);
            }
            Path realRun = Files.createDirectories(realWs.resolve(Long.toString(runId))).toRealPath();
            if (!realRun.startsWith(realWs) || !realRun.getParent().equals(realWs)) {
                throw new IllegalStateException("run directory escapes workspace: " + realRun);
            }
            return realRun;
        } catch (IOException e) {
            throw new IllegalStateException("cannot prepare run workspace workspaceId="
                    + workspaceId + ", runId=" + runId, e);
        }
    }

    public Path resolveExisting(long workspaceId, long runId) {
        requirePositive(workspaceId, "workspaceId");
        requirePositive(runId, "runId");
        Path candidate = root.resolve(Long.toString(workspaceId)).resolve(Long.toString(runId));
        try {
            if (!Files.isDirectory(candidate)) {
                throw new IllegalStateException("run workspace missing: workspaceId="
                        + workspaceId + ", runId=" + runId);
            }
            return candidate.toRealPath();
        } catch (IOException e) {
            throw new IllegalStateException("run workspace unreadable: workspaceId="
                    + workspaceId + ", runId=" + runId, e);
        }
    }

    public void delete(long workspaceId, long runId) {
        requirePositive(workspaceId, "workspaceId");
        requirePositive(runId, "runId");
        Path candidate = root.resolve(Long.toString(workspaceId)).resolve(Long.toString(runId));
        if (!Files.exists(candidate, LinkOption.NOFOLLOW_LINKS)) return;
        Path realRoot;
        try {
            realRoot = root.toRealPath();
        } catch (IOException e) {
            throw new IllegalStateException("run workspace root unreadable: " + root, e);
        }
        if (Files.isSymbolicLink(candidate)) {
            throw new IllegalStateException("refusing to delete symlinked run workspace: " + candidate);
        }
        try {
            Path real = candidate.toRealPath();
            if (!real.startsWith(realRoot) || !real.getParent().getParent().equals(realRoot)) {
                throw new IllegalStateException("refusing to delete outside run root: " + real);
            }
            Files.walkFileTree(real, new SimpleFileVisitor<>() {
                @Override public FileVisitResult visitFile(Path file, BasicFileAttributes attrs)
                        throws IOException {
                    Files.delete(file);
                    return FileVisitResult.CONTINUE;
                }
                @Override public FileVisitResult postVisitDirectory(Path dir, IOException exc)
                        throws IOException {
                    if (exc != null) throw exc;
                    Files.delete(dir);
                    return FileVisitResult.CONTINUE;
                }
            });
        } catch (IOException e) {
            throw new IllegalStateException("cannot delete run workspace workspaceId="
                    + workspaceId + ", runId=" + runId, e);
        }
    }

    private void requireEnabled() {
        if (!enabled) {
            throw new IllegalStateException("run workspace is disabled by aiworker.workflow.run-workspace.enabled");
        }
    }

    private static void requirePositive(long value, String name) {
        if (value <= 0) throw new IllegalArgumentException(name + " must be positive: " + value);
    }
}
```

- [x] **Step 4：ScriptWorkflowAdapter 接线**

```java
    private final RunWorkspaceService runWorkspace;

    public ScriptWorkflowAdapter(SandboxService sandbox, Path runWorkspaceRoot, SandboxProperties properties) {
        this(sandbox, new RunWorkspaceService(runWorkspaceRoot.toString(), true),
                properties, 300, new ObjectMapper());
    }

    @Autowired
    public ScriptWorkflowAdapter(SandboxService sandbox,
                                 RunWorkspaceService runWorkspace,
                                 SandboxProperties properties,
                                 @Value("${aiworker.workflow.dag-runtime.script-max-timeout-seconds:300}")
                                 int maxTimeoutSeconds, ObjectMapper mapper) {
        this.sandbox = sandbox;
        this.runWorkspace = runWorkspace;
        this.properties = properties;
        this.maxTimeoutSeconds = maxTimeoutSeconds;
        this.mapper = mapper;
    }
```

`execute` 中 `Path workspace = workspace(context);` 改为 `Path workspace = runWorkspace.ensure(context.workspaceId(), context.runId());`，删除私有 `workspace(...)` 方法。配置文件保留 `dag-runtime.run-workspace-root` 作为兼容别名，新增：

```yaml
    run-workspace:
      enabled: ${AIWORKER_RUN_WORKSPACE_ENABLED:true}
      root: ${AIWORKER_RUN_WORKSPACE_ROOT:${aiworker.workflow.dag-runtime.run-workspace-root}}
```

- [x] **Step 5：验证通过**

Run: `JAVA_HOME="/d/Software Install Package/Java/jdk-21" mvn -pl aiworker-server -Dtest=RunWorkspaceServiceTest,DagBuiltInAdaptersTest,DagWorkflowRunnerIntegrationTest test -B`

Expected: 0 failures，0 errors，真实退出码 0。

> **执行记录（2026-12-03）：** `RunWorkspaceService` 落地；`ScriptWorkflowAdapter` 改为统一经 service 取目录（旧三参构造器保留，5 参 Path 构造器被新 5 参构造器替代，测试构造点同步更新）；`application.yml` 新增 `aiworker.workflow.run-workspace.{enabled,root}`，root 兼容旧 `dag-runtime.run-workspace-root`。聚焦 43 用例 0 失败 0 错误，exit 0；`RunWorkspaceServiceTest` 5/5（Windows 符号链接用例改用 junction 回退实际执行，无跳过）。未提交。

---

### Task 2：文件产物契约、manifest 与运行期校验

**Files:**
- Create: `aiworker-server/src/main/java/com/aiworker/workflow/artifact/ArtifactFileSpec.java`
- Modify: `aiworker-server/src/main/java/com/aiworker/workflow/artifact/ArtifactContract.java`
- Modify: `aiworker-server/src/main/java/com/aiworker/workflow/compiler/WorkflowParser.java`
- Create: `aiworker-server/src/main/java/com/aiworker/workflow/artifact/RunArtifactEntity.java`
- Create: `aiworker-server/src/main/java/com/aiworker/workflow/repository/RunArtifactMapper.java`
- Create: `aiworker-server/src/main/java/com/aiworker/workflow/artifact/RunArtifactService.java`
- Create: `aiworker-server/src/main/resources/db/migration/{h2,mysql,kingbase}/V210__workflow_run_artifact.sql`
- Modify: `aiworker-server/src/main/java/com/aiworker/workflow/runtime/DagWorkflowRunner.java`
- Test: `aiworker-server/src/test/java/com/aiworker/workflow/artifact/RunArtifactServiceTest.java`
- Test: `aiworker-server/src/test/java/com/aiworker/workflow/artifact/ArtifactContractValidatorTest.java`（回归）

**Interfaces:**
- Produces: `record ArtifactFileSpec(String path, String contentType, boolean required)`。
- Produces: `ArtifactContract(String contentType, List<String> requiredFields, long maxBytes, List<ArtifactFileSpec> files)`，保留三参构造器 `files=List.of()`。
- Produces: `RunArtifactService.collect(long runId, long workspaceId, String nodeName, int attemptNo, int reworkNo, Path runWorkspace, ArtifactContract contract): List<RunArtifactEntity>`；required 文件缺失抛 `ArtifactViolationException`。
- Produces: `RunArtifactEntity` 字段 `id, runId, workspaceId, nodeName, attemptNo, reworkNo, relativePath, mediaType, byteSize, sha256, required, createTime`。
- Produces: `RunArtifactService.list(long runId, long workspaceId): List<RunArtifactEntity>`。

- [x] **Step 1：编写失败测试**

```java
package com.aiworker.workflow.artifact;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class RunArtifactServiceTest {
    @TempDir Path runWorkspace;

    @Test
    void collectsSha256AndSizeForDeclaredFiles() throws Exception {
        Files.writeString(runWorkspace.resolve("report.md"), "hello");
        ArtifactContract contract = new ArtifactContract("json", List.of(), 1024L,
                List.of(new ArtifactFileSpec("report.md", "text/markdown", true)));
        RunArtifactService service = new RunArtifactService(null);

        var collected = service.validateAndDescribe(runWorkspace, contract);

        assertEquals(1, collected.size());
        assertEquals("report.md", collected.get(0).relativePath());
        assertEquals(5L, collected.get(0).byteSize());
        assertEquals("2cf24dba5fb0a30e26e83b2ac5b9e29e1b161e5c1fa7425e73043362938b9824",
                collected.get(0).sha256());
    }

    @Test
    void missingRequiredFileFailsClosed() {
        ArtifactContract contract = new ArtifactContract("json", List.of(), 1024L,
                List.of(new ArtifactFileSpec("missing.json", "application/json", true)));
        RunArtifactService service = new RunArtifactService(null);
        assertThrows(ArtifactViolationException.class,
                () -> service.validateAndDescribe(runWorkspace, contract));
    }

    @Test
    void pathTraversalAndAbsolutePathsAreRejected() throws Exception {
        ArtifactContract contract = new ArtifactContract("json", List.of(), 1024L,
                List.of(new ArtifactFileSpec("../escape.txt", "text/plain", true)));
        RunArtifactService service = new RunArtifactService(null);
        assertThrows(ArtifactViolationException.class,
                () -> service.validateAndDescribe(runWorkspace, contract));
    }
}
```

- [x] **Step 2：运行并确认失败**

Run: `JAVA_HOME="/d/Software Install Package/Java/jdk-21" mvn -pl aiworker-server -Dtest=RunArtifactServiceTest test -B`

Expected: 编译失败，缺少 `ArtifactFileSpec`/`RunArtifactService`/`ArtifactViolationException`。

- [x] **Step 3：扩展契约与解析**

```java
public record ArtifactFileSpec(String path, String contentType, boolean required) {}

public record ArtifactContract(String contentType, List<String> requiredFields, long maxBytes,
                               List<ArtifactFileSpec> files) {
    public ArtifactContract(String contentType, List<String> requiredFields, long maxBytes) {
        this(contentType, requiredFields, maxBytes, List.of());
    }
    public ArtifactContract {
        requiredFields = requiredFields == null ? List.of() : List.copyOf(requiredFields);
        files = files == null ? List.of() : List.copyOf(files);
    }
}
```

`WorkflowParser.parseArtifactContract` 解析可选数组 `files`，每项必须有非空 `path`；`contentType` 缺失时按扩展名推断；`required` 默认 true。`WorkflowSchemaValidator` 拒绝绝对路径、`..`、空 path，`files` 上限 32 项。

- [x] **Step 4：实现校验与持久化**

`RunArtifactService.validateAndDescribe(Path runWorkspace, ArtifactContract contract)` 先用 `RunWorkspaceLayout.resolveNoFollow(runWorkspace, spec.path())` 拒绝绝对路径/`..`，再用 `toRealPath(NOFOLLOW)` 校验 containment；读取字节流计算 SHA-256 与长度，超过 `maxBytes` 抛 `ArtifactViolationException("artifact_too_large:" + path)`。required 缺失抛 `artifact_missing:<path>`。

`collect(...)` 调 `validateAndDescribe` 后逐条 insert 到 `aiworker_workflow_run_artifact`；唯一键 `(run_id, node_name, attempt_no, rework_no, relative_path)`，重复收集用 `insert ignore` 语义（先 select 再 insert，冲突视为已存在）。

V210 三库：

```sql
CREATE TABLE aiworker_workflow_run_artifact (
  id BIGINT NOT NULL PRIMARY KEY,
  run_id BIGINT NOT NULL,
  workspace_id BIGINT NOT NULL,
  node_name VARCHAR(128) NOT NULL,
  attempt_no INT NOT NULL,
  rework_no INT NOT NULL,
  relative_path VARCHAR(512) NOT NULL,
  media_type VARCHAR(128),
  byte_size BIGINT NOT NULL,
  sha256 VARCHAR(64) NOT NULL,
  required BOOLEAN NOT NULL,
  create_time TIMESTAMP NOT NULL,
  CONSTRAINT uk_workflow_run_artifact UNIQUE (run_id, node_name, attempt_no, rework_no, relative_path)
);
CREATE INDEX idx_workflow_run_artifact_run ON aiworker_workflow_run_artifact (workspace_id, run_id);
```

- [x] **Step 5：接入 DagWorkflowRunner**

`prepareNode` 在 adapter 返回 `SUCCEEDED` 且 `step.artifactContract()` 非空时：

```java
if (status == DagNodeStatus.SUCCEEDED && step.artifactContract() != null
        && !step.artifactContract().files().isEmpty()) {
    try {
        artifacts.collect(lease.runId(), context.workspaceId(), step.name(), attemptNo, reworkNo,
                runWorkspace.ensure(context.workspaceId(), lease.runId()), step.artifactContract());
    } catch (ArtifactViolationException e) {
        result = StepResult.failed("artifact contract violated on node '" + step.name() + "': " + e.getMessage());
        status = DagNodeStatus.FAILED;
    }
}
```

产物违约复用现有 attempt retry 路径；重试耗尽后进入 `failed`，不写入 `succeeded`。

- [x] **Step 6：验证通过**

Run: `JAVA_HOME="/d/Software Install Package/Java/jdk-21" mvn -pl aiworker-server -Dtest=RunArtifactServiceTest,ArtifactContractValidatorTest,WorkflowCompilerTest,DagWorkflowRunnerIntegrationTest,WorkflowSchemaSmokeTest test -B`

Expected: 0 failures，0 errors，真实退出码 0。

> **执行记录（2026-12-03）：** 新增 `ArtifactFileSpec`、`ArtifactViolationException`、`RunWorkspaceLayout`、`RunArtifactService`、`WorkflowRunArtifactEntity/Mapper`、V210 三库迁移；`ArtifactContract` 增加 `files` 并保留三参构造器；解析器解析 `files` 并按扩展名推断 media type，schema 校验拒绝绝对路径/`..`/空白路径与超过 32 项；`DagWorkflowRunner.prepareNode` 在节点成功后校验并落库，违约转 FAILED 复用既有 retry。**过程中发现并修复既有缺陷**：全局 Jackson `long→String` 使 DAG 快照回放时 `artifactContract.maxBytes` 变成文本，任何带 artifactContract 的 DAG 运行都会在快照重放处解析失败；`WorkflowParser.longOrNull` 现接受数字字符串，并补 `DagRunSnapshotServiceTest.snapshotWithStringifiedLongsStillParses` 回归。聚焦 59 用例 0 失败 0 错误，exit 0。未提交。

---

### Task 3：产物查询与受控下载 API

**Files:**
- Create: `aiworker-server/src/main/java/com/aiworker/workflow/api/WorkflowArtifactController.java`
- Test: `aiworker-server/src/test/java/com/aiworker/workflow/api/WorkflowArtifactControllerTest.java`

**Interfaces:**
- Produces: `GET /api/v1/workflows/runs/{runId}/artifacts`（Header `X-Workspace-Id`）→ 产物元数据列表。
- Produces: `GET /api/v1/workflows/runs/{runId}/artifacts/{artifactId}/content` → 流式下载 + `Content-Type` + `Content-Disposition`。
- 两类接口均先按 `workspaceId + runId` 校验 run 归属，跨租户返回 404；下载再用 `RunWorkspaceService.resolveExisting` + 相对路径 containment 打开文件。

- [x] **Step 1：编写失败测试**

用 `@SpringBootTest(webEnvironment = NONE)` + MockMvc-less 直接调用 controller：构造两个 workspace 的 run，断言跨 workspace 查询/下载返回 404（`R.fail` 或抛 `NotFoundException`，与 `WorkflowController` 现有语义一致），同 workspace 返回产物元数据且 `Content-Type` 与入库值一致。

- [x] **Step 2：实现 controller**

```java
@GetMapping("/{runId}/artifacts")
public R<List<RunArtifactEntity>> artifacts(@PathVariable long runId,
        @RequestHeader("X-Workspace-Id") long workspaceId) {
    workflowService.requireRun(runId, workspaceId); // 新增：跨租户 404
    return R.ok(artifacts.list(runId, workspaceId));
}
```

下载返回 `ResponseEntity<Resource>`，`Content-Length` 取入库 `byteSize`，打开前重新计算 SHA-256 与入库值比对；不一致返回 409 `artifact_content_changed`，防止下载到被替换的文件。

- [x] **Step 3：验证通过**

Run: `JAVA_HOME="/d/Software Install Package/Java/jdk-21" mvn -pl aiworker-server -Dtest=WorkflowArtifactControllerTest,WorkflowControllerTest test -B`

Expected: 0 failures，0 errors，真实退出码 0。

> **执行记录（2026-12-03）：** 新增 `WorkflowArtifactController`（列表 + 流式下载）；`RunArtifactService` 增加 `get(artifactId, runId, workspaceId)` 归属查询与 `matchesManifest` 大小+SHA-256 复核。列表沿用项目 `R.fail("run not found: ...")` 语义，下载对跨租户/他人 run 的 artifact 返回 HTTP 404，内容被替换返回 409 `artifact_content_changed`；路径统一经 `RunWorkspaceService.resolveExisting` + `RunWorkspaceLayout.resolveExistingFile` containment，符号链接与逃逸直接视为内容不可用。`Content-Disposition` 使用 UTF-8 文件名，异常 media type 降级为 `application/octet-stream`。聚焦 9 用例（新增 5 + 既有 4）0 失败 0 错误，exit 0。未提交。

---

### Task 4：Checkpoint 与 restore

**Files:**
- Create: `aiworker-server/src/main/java/com/aiworker/workflow/runtime/RunCheckpointEntity.java`
- Create: `aiworker-server/src/main/java/com/aiworker/workflow/repository/RunCheckpointMapper.java`
- Create: `aiworker-server/src/main/java/com/aiworker/workflow/runtime/RunCheckpointService.java`
- Create: `aiworker-server/src/main/resources/db/migration/{h2,mysql,kingbase}/V211__workflow_run_checkpoint.sql`
- Modify: `aiworker-server/src/main/java/com/aiworker/workflow/runtime/DagWorkflowRunner.java`（pause/成功后按配置 checkpoint）
- Modify: `aiworker-server/src/main/java/com/aiworker/workflow/runtime/DagWorkflowResumer.java`（workspace 缺失时恢复最新 checkpoint）
- Test: `aiworker-server/src/test/java/com/aiworker/workflow/runtime/RunCheckpointServiceTest.java`

**Interfaces:**
- Produces: `RunCheckpointService.create(long runId, long workspaceId, String label): RunCheckpointEntity` — 复制 `{root}/{ws}/{run}` 到 `{root}/.checkpoints/{ws}/{run}/{checkpointId}`，写入 manifest（相对路径+sha256+字节数）。
- Produces: `RunCheckpointService.restore(long runId, long workspaceId, long checkpointId): Path` — 校验归属与 manifest 后清空并回填 run 目录。
- Produces: `RunCheckpointService.latest(long runId, long workspaceId): Optional<RunCheckpointEntity>`。
- Produces: `RunCheckpointEntity` 字段 `id, runId, workspaceId, label, state, relativeDir, fileCount, byteSize, manifestSha256, createTime, expiresAt`。
- 配置：`aiworker.workflow.checkpoint.mode=node|pause|off`（默认 `pause`）、`max-total-bytes`（默认 256MB）、`retention-hours`（默认 72）。

- [x] **Step 1：失败测试**

`createCopiesTreeAndManifest`：目录含嵌套文件，checkpoint 后可读 manifest，文件数与字节数正确。
`restoreReplacesWorkspaceWithCheckpointContent`：checkpoint 后删除/篡改 workspace，restore 后内容回到 checkpoint 状态。
`restoreRejectsCrossWorkspaceCheckpoint`：ws2 不能 restore ws1 的 checkpoint。
`checkpointRejectsSymlinkOrEscape`：workspace 内符号链接不跟随、直接失败。

- [x] **Step 2：实现**

复制使用 `Files.walkFileTree` + `NOFOLLOW_LINKS`，遇到符号链接抛 `IllegalStateException`；单文件与总量超限 fail-closed；目标目录先复制到 `{checkpointId}.tmp` 再原子 rename。restore 前校验 `manifestSha256`，不一致拒绝；先回填到 `{runDir}.restore.tmp` 再替换，避免半恢复。

`DagWorkflowRunner` 在 `store.pauseRun` 之后、配置为 `pause` 时创建 checkpoint；`node` 模式在每批成功落库后创建。resumer 在 `RunWorkspaceService.resolveExisting` 抛缺失异常时调用 `latest`，不存在则保持 fail-closed。

- [x] **Step 3：验证通过**

Run: `JAVA_HOME="/d/Software Install Package/Java/jdk-21" mvn -pl aiworker-server -Dtest=RunCheckpointServiceTest,DagWorkflowResumeIntegrationTest,WorkflowPhase1AcceptanceTest test -B`

Expected: 0 failures，0 errors，真实退出码 0。

> **执行记录（2026-12-03）：** 新增 `RunCheckpointEntity/Mapper`、`RunCheckpointService`、V211 三库迁移（h2/mysql/kingbase）；`application.yml` 增加 `aiworker.workflow.checkpoint.{mode,max-total-bytes,retention-hours}`（默认 pause / 256MB / 72h）。复制用 `walkFileTree`（不跟随链接）+ 每个路径 `toRealPath` containment（覆盖 Windows junction 不报 `isSymbolicLink` 的情况），单文件/总量超限 fail-closed；先写 `{id}.tmp` 再原子移动到 `{root}/.checkpoints/{ws}/{run}/{id}`，manifest（路径+字节数+sha256）与入库 `manifest_sha256` 双重校验。restore 先校验 checkpoint 归属与 manifest，再回填 `{runDir}.restore.tmp` 后替换 run 目录；跨 workspace 返回 `checkpoint not found`。`DagWorkflowRunner` 在暂停落库后（mode=pause|node）与每批成功落库后（mode=node）创建 checkpoint，失败仅告警不改变运行状态；审批型 run 尚无 workspace 时先建空目录再快照，避免恢复阶段误判无 checkpoint。`DagWorkflowResumer` 在 workspace 缺失时恢复最新 checkpoint，无 checkpoint 则携带原因 fail-closed。聚焦 23 用例（`RunCheckpointServiceTest` 7、`DagWorkflowResumeIntegrationTest` 14 含新增缺失目录恢复用例、`WorkflowPhase1AcceptanceTest` 2）0 失败 0 错误，exit 0。未提交。

---

### Task 5：保留期与空闲回收

**Files:**
- Create: `aiworker-server/src/main/java/com/aiworker/workflow/runtime/RunWorkspaceReaper.java`
- Modify: `aiworker-server/src/main/java/com/aiworker/workflow/runtime/RunWorkspaceService.java`（新增 `listRunDirs`）
- Test: `aiworker-server/src/test/java/com/aiworker/workflow/runtime/RunWorkspaceReaperTest.java`

**Interfaces:**
- Produces: `RunWorkspaceReaper.sweep(): int` — 删除 `completed_at < now - retention` 且状态属于 `succeeded/failed/cancelled/timed_out` 的运行目录与 checkpoint；`running/paused/pending` 与有效 lease 一律跳过。
- 配置：`aiworker.workflow.run-workspace.retention-hours`（默认 168）、`cleanup-interval-ms`（默认 3600000）、`cleanup-initial-delay-ms`。

- [x] **Step 1：失败测试**

`reapsOnlyFinishedRunsPastRetention`：用内存 mapper 构造 4 个 run（succeeded 过期、succeeded 未过期、running 过期、paused 过期），sweep 只删第一个。
`orphanDirectoryWithoutRunRowIsReapedAfterGrace`：无对应 run 行且目录 mtime 超过宽限期才删除。
`reaperFailureOnOneRunDoesNotAbortTheBatch`：单个删除抛异常时继续处理其余目录并记录。

- [x] **Step 2：实现与调度**

`@Scheduled(fixedDelayString = "${aiworker.workflow.run-workspace.cleanup-interval-ms:3600000}", initialDelayString = "${aiworker.workflow.run-workspace.cleanup-initial-delay-ms:3600000}")`；按 `{workspaceId}/{runId}` 两级目录遍历，逐 run 查 `aiworker_workflow_run`，任何 DB 查询异常跳过该 run 而非删除。删除复用 `RunWorkspaceService.delete`，checkpoint 目录按 runId 一并删除。

- [x] **Step 3：验证通过**

Run: `JAVA_HOME="/d/Software Install Package/Java/jdk-21" mvn -pl aiworker-server -Dtest=RunWorkspaceReaperTest,RunWorkspaceServiceTest test -B`

Expected: 0 failures，0 errors，真实退出码 0。

> **执行记录（2026-12-03）：** 新增 `RunWorkspaceReaper`（`@Scheduled` fixedDelay/initialDelay 可配）；`RunWorkspaceService` 增加 `listRunDirs()`（跳过符号链接/junction 与数字名以外的条目）、`deleteCheckpoints(ws,run)`（3 层 containment）并抽取统一 `deleteContained`。回收条件：run 行存在时必须是 `succeeded/failed/cancelled/timed_out`、无有效 lease、`completed_at` 早于 retention；无 run 行时按目录 mtime 超过 orphan grace 才删。单个 run 的查询/删除异常只告警并继续；checkpoint 目录与 `aiworker_workflow_run_checkpoint` 行一并清理。配置：`aiworker.workflow.run-workspace.{retention-hours=168,orphan-grace-hours=24,cleanup-interval-ms,cleanup-initial-delay-ms}`。聚焦 9 用例（`RunWorkspaceReaperTest` 4、`RunWorkspaceServiceTest` 5）0 失败 0 错误，exit 0。未提交。

---

### Task 6：多仓库 checkout 与 Git 凭据隔离

**Files:**
- Create: `aiworker-server/src/main/java/com/aiworker/workflow/runtime/RunRepositoryService.java`
- Create: `aiworker-server/src/main/java/com/aiworker/workflow/runtime/GitCommandRunner.java`
- Test: `aiworker-server/src/test/java/com/aiworker/workflow/runtime/RunRepositoryServiceTest.java`

**Interfaces:**
- Consumes: run 输入 `inputs.repositories = [{name, url, ref}]`（最多 8 个）。
- Produces: `RunRepositoryService.checkout(long workspaceId, long runId, List<RepositorySpec> repos): List<Path>` — 克隆到 `{runWorkspace}/repos/{name}`。
- 约束：`name` 仅允许 `[A-Za-z0-9._-]{1,64}`；`url` 仅允许 `https://` 与（测试/本地部署开关开启时的）`file://`；`ref` 可选，clone 后 `git checkout --detach <ref>`。
- 凭据：token 只经进程环境 `AIWORKER_GIT_TOKEN` + 临时 0600 askpass 文件传入，命令参数与日志中出现 `https://user:token@` 时先脱敏；运行结束删除 askpass 文件；`GIT_TERMINAL_PROMPT=0`、`GIT_CONFIG_NOSYSTEM=1`。

- [x] **Step 1：失败测试**

使用本地 bare 仓库（`@TempDir` 内 `git init --bare` + 提交一个文件）验证：
`cloneLocalFileRepositoryIntoRunWorkspace`、`checkoutDetachedRef`、`rejectsNameTraversalAndNonHttpsUrl`（`allow-local-repos=false` 时 file:// 被拒绝）、`tokenNeverAppearsInLogsOrCommandErrors`。

- [x] **Step 2：实现**

```java
public record RepositorySpec(String name, String url, String ref) {}

public List<Path> checkout(long workspaceId, long runId, List<RepositorySpec> repos) {
    Path runWorkspace = runWorkspaceService.ensure(workspaceId, runId);
    for (RepositorySpec repo : repos) {
        // 校验 name/url，克隆到 repos/{name}；超时 120s；失败抛 IllegalStateException
    }
}
```

`GitCommandRunner` 用 `ProcessBuilder`，redirectErrorStream，读取输出并用 `redact()` 去掉凭据；超时 `destroyForcibly()`。

- [x] **Step 3：验证通过**

Run: `JAVA_HOME="/d/Software Install Package/Java/jdk-21" mvn -pl aiworker-server -Dtest=RunRepositoryServiceTest test -B`

Expected: 0 failures，0 errors（本机无 git 时用 `Assumptions` 跳过并说明），真实退出码 0。

> **执行记录（2026-12-03）：** 新增 `RunRepositoryService`（`RepositorySpec(name,url,ref)`，最多 8 个，先全量校验再 clone，避免部分落地；克隆到 `{runWorkspace}/repos/{name}`，重复/已存在 fail-closed）与 `GitCommandRunner`（`@Component`；`GIT_TERMINAL_PROMPT=0`、`GIT_CONFIG_NOSYSTEM=1`、token 仅经 `AIWORKER_GIT_TOKEN` + 临时 askpass（POSIX 0700）传递并在 finally 删除；输出与命令统一 `redact()` 掩码 URL userinfo 与字面 token；超时强制销毁）。`name` 限 `[A-Za-z0-9._-]{1,64}`，url 默认仅 `https://`，`file://` 需 `aiworker.workflow.git.allow-local-repos=true`；`ref` 拒绝前导 `-` 等非法字符并以 `git checkout --detach` 落地。配置：`aiworker.workflow.git.{allow-local-repos=false,timeout-seconds=120}`。`RunRepositoryServiceTest` 5/5（本机 git 2.54 实际克隆，无跳过）exit 0。未提交。

---

### Task 7：静态预览、过期与访问授权

**Files:**
- Create: `aiworker-server/src/main/java/com/aiworker/workflow/runtime/RunPreviewEntity.java`
- Create: `aiworker-server/src/main/java/com/aiworker/workflow/repository/RunPreviewMapper.java`
- Create: `aiworker-server/src/main/java/com/aiworker/workflow/runtime/RunPreviewService.java`
- Create: `aiworker-server/src/main/java/com/aiworker/workflow/api/WorkflowPreviewController.java`
- Create: `aiworker-server/src/main/resources/db/migration/{h2,mysql,kingbase}/V212__workflow_run_preview.sql`
- Test: `aiworker-server/src/test/java/com/aiworker/workflow/runtime/RunPreviewServiceTest.java`
- Test: `aiworker-server/src/test/java/com/aiworker/workflow/api/WorkflowPreviewControllerTest.java`

**Interfaces:**
- Produces: `RunPreviewService.publish(long runId, long workspaceId, String relativeDir): RunPreviewEntity` — 只接受 run workspace 内目录，复制到 `{root}/.previews/{ws}/{run}/{previewId}`，生成 `index.html` 缺失时的目录清单。
- Produces: `RunPreviewService.resolve(long runId, long workspaceId, String path): Path` — 过期返回 410；跨租户 404；路径 containment。
- Produces: `GET /api/v1/workflows/runs/{runId}/preview/{*path}`（Header `X-Workspace-Id`）→ 只读静态响应，`X-Content-Type-Options: nosniff`，禁止目录穿越。
- 配置：`aiworker.workflow.preview.enabled`（默认 false）、`ttl-hours`（默认 24）、`max-bytes`（默认 128MB）。

- [x] **Step 1：失败测试**

`publishCopiesOnlyTheDeclaredDirectory`、`expiredPreviewReturnsGone`、`crossWorkspacePreviewIsNotFound`、`dotDotAndAbsolutePathsAreRejected`、`disabledPreviewFailsClosed`。

- [x] **Step 2：实现**

发布时遍历源目录 `NOFOLLOW_LINKS`、拒绝符号链接、总量超限失败；复制到临时目录后 rename。过期由 `expiresAt` 判断并删除目录与行；调度器复用 Task 5 的 reaper 或独立 `@Scheduled`。

- [x] **Step 3：验证通过**

Run: `JAVA_HOME="/d/Software Install Package/Java/jdk-21" mvn -pl aiworker-server -Dtest=RunPreviewServiceTest,WorkflowPreviewControllerTest test -B`

Expected: 0 failures，0 errors，真实退出码 0。

> **执行记录（2026-12-03）：** 新增 `RunPreviewEntity/Mapper`、`RunPreviewService`、`WorkflowPreviewController`、V212 三库迁移（h2/mysql/kingbase）；`application.yml` 增加 `aiworker.workflow.preview.{enabled=false,ttl-hours=24,max-bytes=134217728}`。`publish` 只接受 run workspace 内目录（`RunWorkspaceLayout` containment，拒绝绝对值/`..`/符号链接），`walkFileTree` 不跟随链接、逐个 `toRealPath` 校验（覆盖 Windows junction），总量超限 fail-closed；先复制到 `{previewId}.tmp`，缺 `index.html` 时生成转义后的目录清单，再原子移动到 `{root}/.previews/{ws}/{run}/{previewId}` 并入库。`resolve` 只取调用方 workspace 的最新预览（跨租户 `preview not found` 404），`expiresAt` 到期先删除目录与行再抛 `PreviewGoneException`（410），绝对路径/穿越路径拒绝；控制器拒绝目录穿越，响应固定 `X-Content-Type-Options: nosniff`、inline Content-Disposition 与按扩展名媒体类型。预览默认关闭，关闭时 publish/resolve fail-closed。聚焦 10 用例（`RunPreviewServiceTest` 6、`WorkflowPreviewControllerTest` 4）0 失败 0 错误，exit 0。附带修复 `RunWorkspaceReaper` 双构造器缺少 `@Autowired` 导致 Spring 上下文无法实例化的问题。未提交。

---

## Phase 2 验收门禁

- 节点声明 `artifactContract.files` 后，required 缺失/超限/篡改都会被节点失败拦截；产物元数据含 SHA-256 与字节数。
- checkpoint 可在 workspace 丢失后恢复；跨租户 restore 拒绝；符号链接不跟随。
- 过期运行目录、checkpoint、预览按保留期清理；进行中运行不受影响。
- 多仓库 checkout 名称/URL 受白名单约束，token 不出现在参数、日志和异常中。
- 预览跨租户 404、过期 410、路径穿越拒绝。
- 全量 `mvn -pl aiworker-server test` 真实退出码 0；未提交。

> **执行记录（2026-12-03）：** Phase 2 验收门禁全部满足。全量 `JAVA_HOME="/d/Software Install Package/Java/jdk-21" mvn -pl aiworker-server test -B`：Tests run 5006，Failures 0，Errors 0，Skipped 69（既有 Assumptions 跳过），BUILD SUCCESS，MVN_EXIT=0。未提交。

## 自检清单

- 每个 Task 都有可失败的测试、真实命令、预期失败原因与最小实现；无 TBD/TODO。
- 迁移从 V210 起，三库同版本；不修改 V209 及更早迁移。
- 所有新路径经 `RunWorkspaceService` 或同等 containment 校验，不新增第二套目录拼装。
- 新能力均有开关，关闭时 fail-closed 或保持旧行为。
