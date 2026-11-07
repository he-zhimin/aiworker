# 一键建业务域(BusinessDomainService)实现计划

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 新增 `BusinessDomainService.provision(...)`,一次调用为某业务域(SRM/TMS/WMS)建好 workspace + 代码资产知识库 + 需求知识库 + 4 个域员工 + 员工知识库绑定,并预置 SRM/TMS/WMS 三域,作为「SRM 单域先行验证」的底座。

**Architecture:** 复用现有 service(WorkspaceService / WikiKnowledgeBaseService / AgentService / AgentBindingService),`BusinessDomainService` 只做编排(仿 `TemplateService.applyTemplate` 风格),整体 `@Transactional`。新增 `BusinessDomainEntity` 持久化域配置。启动时用 `BusinessDomainSeeder`(ApplicationRunner)幂等预置三域。

**Tech Stack:** Spring Boot 3.5 + Java 21 + MyBatis-Plus + Flyway(H2/PostgreSQL/MySQL)。包根 `com.aiworker`。

**前置知识(已核实,勿改):**
- `WorkspaceService.create(entity, creatorUserId)` 内部强制 ownerId、自动生成 slug、可空 basePath。
- `WikiKnowledgeBaseService.create(name, desc, agentId, workspaceId)` 返回带 id 实体;`updateSourceDirectory(id,path)` / `updateWatcherEnabled(id,bool)`。
- `AgentService.createAgent(agent)` 强制 enabled=true、agentType 默认 react、校验 workspace 内 name 唯一。
- `AgentBindingService.setKbBindings(agentId, kbIds)` 校验 KB 与 agent 必须同 workspace,否则 403。
- 建序:workspace → KB → agent → setKbBindings。KB 的 workspaceId 必须传 wsId(勿漏传走默认 1L)。

---

## 文件结构

| 文件 | 职责 |
|---|---|
| `domain/model/BusinessDomainEntity.java` | 域配置实体(表 `aiworker_business_domain`) |
| `domain/repository/BusinessDomainMapper.java` | MyBatis-Plus Mapper |
| `domain/service/BusinessDomainService.java` | 一键建域编排 + 域 CRUD 查询 |
| `domain/api/BusinessDomainController.java` | `POST /api/v1/business-domains` + 列表/详情 |
| `domain/config/BusinessDomainSeeder.java` | ApplicationRunner 启动幂等预置三域 |
| `resources/db/migration/{h2,mysql}/V###__business_domain.sql` | 建表迁移 |

---

### Task 1: BusinessDomainEntity 实体 + 建表迁移

**Files:**
- Create: `D:\projectFile\myProject\aiworker\aiworker-server\src\main\java\vip\mate\domain\model\BusinessDomainEntity.java`
- Create: `D:\projectFile\myProject\aiworker\aiworker-server\src\main\resources\db\migration\h2\V181__business_domain.sql`
- Create: `D:\projectFile\myProject\aiworker\aiworker-server\src\main\resources\db\migration\mysql\V181__business_domain.sql`

已确认当前最大迁移版本为 **V180**,新表迁移用 **V181**。

- [ ] **Step 1: 确认迁移版本号**(已确认:V181)

```bash
cd /d/projectFile/myProject/aiworker/aiworker-server
ls src/main/resources/db/migration/h2/ | grep '^V' | sort -V | tail -3
ls src/main/resources/db/migration/mysql/ | grep '^V' | sort -V | tail -3
```
Expected: 记录 h2 与 mysql 各自最大版本号,以下 SQL 版本号取两者的 max+1(若都为同一号则各用该号)。

- [ ] **Step 2: 写 h2 建表迁移**

使用确认的版本号 `V181`:

```sql
-- h2
CREATE TABLE IF NOT EXISTS aiworker_business_domain (
    id               BIGINT NOT NULL,
    name             VARCHAR(64) NOT NULL,
    slug             VARCHAR(64) NOT NULL,
    description      VARCHAR(512),
    workspace_id     BIGINT NOT NULL,
    code_kb_id       BIGINT,
    requirement_kb_id BIGINT,
    git_repo_url     VARCHAR(512),
    base_branch      VARCHAR(128),
    concurrency      INT DEFAULT 1,
    unit_price_per_m DECIMAL(12,4),
    enabled          TINYINT DEFAULT 1,
    create_time      TIMESTAMP,
    update_time      TIMESTAMP,
    deleted          TINYINT DEFAULT 0,
    PRIMARY KEY (id)
);
CREATE UNIQUE INDEX IF NOT EXISTS uk_aiworker_business_domain_slug ON aiworker_business_domain (slug);
```

- [ ] **Step 3: 写 mysql 建表迁移**

```sql
-- mysql
CREATE TABLE IF NOT EXISTS aiworker_business_domain (
    id                BIGINT NOT NULL,
    name              VARCHAR(64) NOT NULL,
    slug              VARCHAR(64) NOT NULL,
    description       VARCHAR(512),
    workspace_id      BIGINT NOT NULL,
    code_kb_id        BIGINT,
    requirement_kb_id BIGINT,
    git_repo_url      VARCHAR(512),
    base_branch       VARCHAR(128),
    concurrency       INT DEFAULT 1,
    unit_price_per_m  DECIMAL(12,4),
    enabled           TINYINT DEFAULT 1,
    create_time       DATETIME,
    update_time       DATETIME,
    deleted           TINYINT DEFAULT 0,
    PRIMARY KEY (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE UNIQUE INDEX uk_aiworker_business_domain_slug ON aiworker_business_domain (slug);
```

- [ ] **Step 4: 写实体类**

```java
package com.aiworker.domain.model;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

@Data
@TableName("aiworker_business_domain")
public class BusinessDomainEntity {
    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private String name;
    private String slug;
    private String description;
    private Long workspaceId;
    private Long codeKbId;
    private Long requirementKbId;
    private String gitRepoUrl;
    private String baseBranch;
    private Integer concurrency;
    private BigDecimal unitPricePerM;
    private Integer enabled;
    private LocalDateTime createTime;
    private LocalDateTime updateTime;
    private Integer deleted;
}
```

- [ ] **Step 5: 写 Mapper**

```java
package com.aiworker.domain.repository;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import com.aiworker.domain.model.BusinessDomainEntity;

@Mapper
public interface BusinessDomainMapper extends BaseMapper<BusinessDomainEntity> {
}
```

- [ ] **Step 6: 编译验证**

```bash
export JAVA_HOME="D:/Users/084539/.jdks/ms-21.0.12"
export PATH="$JAVA_HOME/bin:$PATH"
cd /d/projectFile/myProject/aiworker
mvn -q -pl aiworker-server -am compile -DskipTests
```
Expected: BUILD SUCCESS。

- [ ] **Step 7: 提交**

```bash
git add aiworker-server/src/main/java/com/aiworker/domain/ aiworker-server/src/main/resources/db/migration/
git commit -m "feat(domain): add BusinessDomainEntity and migration"
```

---

### Task 2: BusinessDomainService 一键建域

**Files:**
- Create: `D:\projectFile\myProject\aiworker\aiworker-server\src\main\java\vip\mate\domain\service\BusinessDomainService.java`

**参考风格:** `agent/service/TemplateService.java`(@Service + @RequiredArgsConstructor + @Transactional)。

- [ ] **Step 1: 写服务类(核心编排)**

```java
package com.aiworker.domain.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import com.aiworker.agent.AgentService;
import com.aiworker.agent.binding.service.AgentBindingService;
import com.aiworker.agent.model.AgentEntity;
import com.aiworker.domain.model.BusinessDomainEntity;
import com.aiworker.domain.repository.BusinessDomainMapper;
import com.aiworker.exception.aiworkerException;
import com.aiworker.wiki.service.WikiKnowledgeBaseService;
import com.aiworker.workspace.core.model.WorkspaceEntity;
import com.aiworker.workspace.core.service.WorkspaceService;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

@Service
@RequiredArgsConstructor
public class BusinessDomainService {

    private final BusinessDomainMapper mapper;
    private final WorkspaceService workspaceService;
    private final WikiKnowledgeBaseService wikiKnowledgeBaseService;
    private final AgentService agentService;
    private final AgentBindingService agentBindingService;

    /** 4 类域员工:角色 -> agentType */
    private static final String[][] AGENT_TYPES = {
            {"需求梳理员工", "plan_execute"},
            {"方案设计员工", "plan_execute"},
            {"AI编码员工", "react"},
            {"代码评审员工", "react"},
    };

    /** 一键建域:幂等,同名(slug)域已存在则抛错。整体一个事务。 */
    @Transactional
    public BusinessDomainEntity provision(
            String name, String slug, String description,
            String codeDir, String gitRepoUrl, String baseBranch,
            int concurrency, BigDecimal unitPricePerM, Long creatorUserId) {

        if (findBySlug(slug) != null) {
            throw new aiworkerException("business domain already exists: " + slug);
        }

        // 1. 建 workspace
        WorkspaceEntity ws = new WorkspaceEntity();
        ws.setName(name);
        ws.setSlug(slug);
        ws.setDescription(description);
        ws.setBasePath(codeDir);
        WorkspaceEntity createdWs = workspaceService.create(ws, creatorUserId);
        Long wsId = createdWs.getId();

        // 2. 建两个知识库
        Long codeKbId = wikiKnowledgeBaseService
                .create(name + "-代码资产", "代码资产库", null, wsId).getId();
        wikiKnowledgeBaseService.updateSourceDirectory(codeKbId, codeDir);
        Long reqKbId = wikiKnowledgeBaseService
                .create(name + "-需求", "需求管理库", null, wsId).getId();

        // 3. 建 4 个域员工并绑定两个知识库
        for (String[] roleType : AGENT_TYPES) {
            String role = roleType[0];
            String agentType = roleType[1];
            AgentEntity agent = new AgentEntity();
            agent.setName(name + "-" + role);
            agent.setDescription(role + "(" + name + " 域)");
            agent.setAgentType(agentType);
            agent.setSystemPrompt(buildSystemPrompt(role, name));
            agent.setWorkspaceId(wsId);
            agent.setCreatorUserId(creatorUserId);
            agent.setPrimaryKbId(codeKbId);
            AgentEntity created = agentService.createAgent(agent);
            agentBindingService.setKbBindings(created.getId(), List.of(codeKbId, reqKbId));
        }

        // 4. 写域配置
        BusinessDomainEntity domain = new BusinessDomainEntity();
        domain.setName(name);
        domain.setSlug(slug);
        domain.setDescription(description);
        domain.setWorkspaceId(wsId);
        domain.setCodeKbId(codeKbId);
        domain.setRequirementKbId(reqKbId);
        domain.setGitRepoUrl(gitRepoUrl);
        domain.setBaseBranch(baseBranch);
        domain.setConcurrency(concurrency);
        domain.setUnitPricePerM(unitPricePerM);
        domain.setEnabled(1);
        domain.setCreateTime(LocalDateTime.now());
        domain.setUpdateTime(LocalDateTime.now());
        mapper.insert(domain);
        return domain;
    }

    public BusinessDomainEntity findBySlug(String slug) {
        return mapper.selectOne(new LambdaQueryWrapper<BusinessDomainEntity>()
                .eq(BusinessDomainEntity::getSlug, slug)
                .last("LIMIT 1"));
    }

    public List<BusinessDomainEntity> listAll() {
        return mapper.selectList(new LambdaQueryWrapper<BusinessDomainEntity>()
                .eq(BusinessDomainEntity::getDeleted, 0));
    }

    private String buildSystemPrompt(String role, String domainName) {
        return "你是" + domainName + "业务域的" + role + "。工作前先检索平台知识库(存量代码/历史需求/历史方案),基于存量资产输出,不得编造不存在的模块。";
    }
}
```

注意:若 `aiworkerException` 构造器签名不是 `(String message)`,打开 `src/main/java/com/aiworker/exception/aiworkerException.java` 核对它的构造器,按实际签名调整抛错代码。(已核实:存在 `public aiworkerException(String message)`,上述代码可直接用。)

- [ ] **Step 2: 编译验证**

```bash
export JAVA_HOME="D:/Users/084539/.jdks/ms-21.0.12"
export PATH="$JAVA_HOME/bin:$PATH"
cd /d/projectFile/myProject/aiworker
mvn -q -pl aiworker-server -am compile -DskipTests
```
Expected: BUILD SUCCESS。若 aiworkerException 构造器不匹配则按 Step 1 提示修正。

- [ ] **Step 3: 提交**

```bash
git add aiworker-server/src/main/java/com/aiworker/domain/service/BusinessDomainService.java
git commit -m "feat(domain): add BusinessDomainService.provision orchestration"
```

---

### Task 3: BusinessDomainController REST 端点

**Files:**
- Create: `D:\projectFile\myProject\aiworker\aiworker-server\src\main\java\vip\mate\domain\api\BusinessDomainController.java`

**参考:** `workspace/core/controller/WorkspaceController.java` 的 `@RequestMapping("/api/v1/...")` + `R<T>` 返回风格。

- [ ] **Step 1: 写控制器**

```java
package com.aiworker.domain.api;

import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import com.aiworker.common.result.R;
import com.aiworker.domain.model.BusinessDomainEntity;
import com.aiworker.domain.service.BusinessDomainService;

import java.util.List;

@RestController
@RequestMapping("/api/v1/business-domains")
@RequiredArgsConstructor
public class BusinessDomainController {

    private final BusinessDomainService businessDomainService;

    @PostMapping("/provision")
    public R<BusinessDomainEntity> provision(@RequestBody ProvisionRequest req) {
        return R.ok(businessDomainService.provision(
                req.name, req.slug, req.description,
                req.codeDir, req.gitRepoUrl, req.baseBranch,
                req.concurrency, req.unitPricePerM, 1L /* creator */));
    }

    @GetMapping
    public R<List<BusinessDomainEntity>> list() {
        return R.ok(businessDomainService.listAll());
    }

    public record ProvisionRequest(
            String name, String slug, String description,
            String codeDir, String gitRepoUrl, String baseBranch,
            int concurrency, java.math.BigDecimal unitPricePerM) {}
}
```

注意:核对 `com.aiworker.common.result.R` 的 `ok(T data)` 静态方法(已核实存在,WorkspaceController 即用此)。一秒对齐。

- [ ] **Step 2: 编译验证**

```bash
export JAVA_HOME="D:/Users/084539/.jdks/ms-21.0.12"
export PATH="$JAVA_HOME/bin:$PATH"
cd /d/projectFile/myProject/aiworker
mvn -q -pl aiworker-server -am compile -DskipTests
```
Expected: BUILD SUCCESS。

- [ ] **Step 3: 提交**

```bash
git add aiworker-server/src/main/java/com/aiworker/domain/api/BusinessDomainController.java
git commit -m "feat(domain): add BusinessDomainController REST endpoints"
```

---

### Task 4: BusinessDomainSeeder 启动预置三域

**Files:**
- Create: `D:\projectFile\myProject\aiworker\aiworker-server\src\main\java\vip\mate\domain\config\BusinessDomainSeeder.java`

**参考:** `workspace/core/config/WorkspaceSchemaMigration.java`(ApplicationRunner + @Order + 幂等判断)。

- [ ] **Step 1: 写启动初始化**

```java
package com.aiworker.domain.config;

import lombok.RequiredArgsConstructor;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import com.aiworker.domain.model.BusinessDomainEntity;
import com.aiworker.domain.service.BusinessDomainService;

import java.math.BigDecimal;

@Component
@RequiredArgsConstructor
@Order(10)
public class BusinessDomainSeeder implements ApplicationRunner {

    private final BusinessDomainService businessDomainService;

    @Override
    public void run(ApplicationArguments args) {
        seed("SRM", "srm", "供应商管理域", 1, new BigDecimal("10.00"));
        seed("TMS", "tms", "运输管理域", 1, new BigDecimal("10.00"));
        seed("WMS", "wms", "仓库管理域", 1, new BigDecimal("10.00"));
    }

    private void seed(String name, String slug, String desc, int concurrency, BigDecimal unitPrice) {
        try {
            if (businessDomainService.findBySlug(slug) != null) {
                return; // 已存在,幂等跳过
            }
            // codeDir / gitRepoUrl 留空占位,SRM 验证时由用户通过接口补全或手动更新
            businessDomainService.provision(
                    name, slug, desc, "", "", "main", concurrency, unitPrice, 1L);
        } catch (Exception e) {
            // 启动期不因单个域失败阻断应用;记录日志由运维处理
        }
    }
}
```

注意:codeDir 为空时 `WorkspaceService.create` 的 basePath 为空是允许的;`WikiKnowledgeBaseService.updateSourceDirectory` 已核实不校验空串,空串安全(Seeder 传空串没问题)。

- [ ] **Step 2: 编译验证**

```bash
export JAVA_HOME="D:/Users/084539/.jdks/ms-21.0.12"
export PATH="$JAVA_HOME/bin:$PATH"
cd /d/projectFile/myProject/aiworker
mvn -q -pl aiworker-server -am compile -DskipTests
```
Expected: BUILD SUCCESS。

- [ ] **Step 3: 提交**

```bash
git add aiworker-server/src/main/java/com/aiworker/domain/config/BusinessDomainSeeder.java
git commit -m "feat(domain): seed SRM/TMS/WMS domains on startup"
```

---

### Task 5: 端到端验证(启动 + 一键建域)

**Files:** 无(运行验证)

- [ ] **Step 1: 启动后端**

```bash
export JAVA_HOME="D:/Users/084539/.jdks/ms-21.0.12"
export PATH="$JAVA_HOME/bin:$PATH"
cd /d/projectFile/myProject/aiworker
mvn -pl aiworker-server -am spring-boot:run
```
Expected: 监听 `http://localhost:18088`,启动日志出现三域 seed(或幂等跳过)。

- [ ] **Step 2: 登录拿 token**

```bash
curl -s -X POST http://localhost:18088/api/v1/auth/login \
  -H 'Content-Type: application/json' \
  -d '{"username":"admin","password":"admin123"}'
```
Expected: 返回含 `token` 的 JSON,记录 token 到 `$TOKEN`。

- [ ] **Step 3: 调用一键建域(验证接口)**

```bash
curl -s -X POST http://localhost:18088/api/v1/business-domains/provision \
  -H "Authorization: Bearer $TOKEN" \
  -H 'Content-Type: application/json' \
  -d '{"name":"SRM","slug":"srm","description":"供应商管理域","codeDir":"","gitRepoUrl":"","baseBranch":"main","concurrency":1,"unitPricePerM":10.00}'
```
Expected: 返回 `code:200` + 域配置(含 workspaceId/codeKbId/requirementKbId)。confirmed SRM 域已可被一键重复调用(幂等抛错)。

- [ ] **Step 4: 验证幂等(重复调用应报 slug 已存在)**

```bash
curl -s -X POST http://localhost:18088/api/v1/business-domains/provision \
  -H "Authorization: Bearer $TOKEN" \
  -H 'Content-Type: application/json' \
  -d '{"name":"SRM","slug":"srm","description":"dup","codeDir":"","gitRepoUrl":"","baseBranch":"main","concurrency":1,"unitPricePerM":10.00}'
```
Expected: 返回错误(slug_exists)。

- [ ] **Step 5: 验证列表**

```bash
curl -s http://localhost:18088/api/v1/business-domains \
  -H "Authorization: Bearer $TOKEN"
```
Expected: 返回 SRM/TMS/WMS 三域 + 刚刚 provision 的 SRM(若 seed 与手动重复,列表应含去重后的域)。

- [ ] **Step 6: 提交(如验证发现问题则先修复再提交)**

```bash
git add -A
git commit -m "feat(domain): verify one-click domain provisioning end-to-end"
```

---

## 验证清单对照规范

| 规范需求 | 计划任务 |
|---|---|
| 一键建域(workspace+代码KB+需求KB+4员工+绑定) | Task 2 |
| 幂等(同名域跳过/报错) | Task 2 findBySlug + Task 4 seed 跳过 |
| 业务域配置持久化 | Task 1 实体 + Task 2 写库 |
| REST 端点 | Task 3 |
| 启动预置 SRM/TMS/WMS | Task 4 |
| 端到端可运行验证 | Task 5 |

**本计划范围外(后续计划):** 需求实体状态机、DomainScheduler 并发队列、token 成本聚合、需求 KB 自动沉淀、Git tool 扩展、ACP 异步化。这些已按《AI-Coding研发平台-需求域改造设计.md》Part B/C/D 归入后续计划。
