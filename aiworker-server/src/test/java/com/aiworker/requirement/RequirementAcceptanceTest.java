package com.aiworker.requirement;

import com.aiworker.agent.quality.AgentQualityGateService;
import com.aiworker.agent.quality.repository.AgentQualityGateMapper;
import com.aiworker.codeproject.model.CodeProjectEntity;
import com.aiworker.codeproject.pr.PullRequestProvider;
import com.aiworker.codeproject.pr.PullRequestResult;
import com.aiworker.codeproject.pr.PullRequestSpec;
import com.aiworker.codeproject.pr.PullRequestStatus;
import com.aiworker.codeproject.repository.CodeProjectMapper;
import com.aiworker.domain.model.BusinessDomainEntity;
import com.aiworker.domain.repository.BusinessDomainMapper;
import com.aiworker.requirement.model.RequirementEntity;
import com.aiworker.requirement.model.RequirementIssueLinkEntity;
import com.aiworker.requirement.repository.RequirementDeliveryMapper;
import com.aiworker.requirement.repository.RequirementIssueLinkMapper;
import com.aiworker.requirement.repository.RequirementMapper;
import com.aiworker.workflow.compiler.ir.StepMode;
import com.aiworker.workflow.compiler.ir.WorkflowStep;
import com.aiworker.workflow.quality.GateDecision;
import com.aiworker.workflow.quality.QualityGateEvaluator;
import com.aiworker.workflow.quality.RunDeliveryPort;
import com.aiworker.workflow.runtime.WorkflowLease;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.TestPropertySource;

import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@TestPropertySource(properties = {
        "spring.datasource.url=jdbc:h2:mem:req_accept_${random.uuid};MODE=MySQL;DATABASE_TO_LOWER=TRUE;CASE_INSENSITIVE_IDENTIFIERS=TRUE;DB_CLOSE_DELAY=-1",
        "spring.ai.dashscope.api-key=test-key",
        "spring.main.web-application-type=none",
        "aiworker.jwt.secret=requirement-accept-it-secret-0123456789",
        "aiworker.workflow.trigger.async-dispatch=false",
        "aiworker.workflow.run-workspace.root=${java.io.tmpdir}/aiworker-req-accept-${random.uuid}"
})
@Import(RequirementAcceptanceTest.AcceptanceStubConfig.class)
class RequirementAcceptanceTest {

    private static final long WORKSPACE = 99L;
    private static final long OWNER = 7L;
    private static final long AGENT = 12L;
    private static final long RUN = 11L;

    @Autowired RequirementService requirements;
    @Autowired RequirementDeliveryService deliveryService;
    @Autowired QualityGateEvaluator evaluator;
    @Autowired AgentQualityGateService gates;
    @Autowired AgentQualityGateMapper gateMapper;
    @Autowired RequirementDeliveryMapper deliveries;
    @Autowired RequirementIssueLinkMapper links;
    @Autowired RequirementMapper requirementMapper;
    @Autowired CodeProjectMapper projects;
    @Autowired BusinessDomainMapper domains;
    @Autowired AcceptanceStubProvider stub;

    @BeforeEach
    void clean() {
        gateMapper.delete(null);
        deliveries.delete(null);
        links.delete(null);
        requirementMapper.delete(null);
        projects.delete(null);
        domains.delete(null);
        insertDomain();
        stub.reset();
    }

    private void insertDomain() {
        BusinessDomainEntity domain = new BusinessDomainEntity();
        domain.setId(1L);
        domain.setName("acceptance");
        domain.setSlug("acceptance");
        domain.setWorkspaceId(WORKSPACE);
        domain.setEnabled(1);
        domain.setDeleted(0);
        domains.insert(domain);
    }

    @Test
    void requirementSpansRepositoriesAndCompletesOnlyWhenAllMerged() {
        RequirementEntity requirement = manualRequirement();
        createProject(1L, "svc-a");
        createProject(2L, "svc-b");
        var first = deliveryService.open(WORKSPACE, requirement.getId(),
                new RequirementDeliveryService.DeliveryRequest(1L, "feat/r", "main", "A", null, RUN), OWNER, false);
        deliveryService.open(WORKSPACE, requirement.getId(),
                new RequirementDeliveryService.DeliveryRequest(2L, "feat/r", "main", "B", null, RUN), OWNER, false);

        stub.merge(first.getPrNumber());
        assertEquals("delivering", deliveryService.sync(WORKSPACE, requirement.getId()).requirementStatus());

        stub.mergeAll();
        var result = deliveryService.sync(WORKSPACE, requirement.getId());
        assertEquals(2, result.total());
        assertEquals(2, result.merged());
        assertEquals("completed", result.requirementStatus());
        assertNotNull(requirements.require(WORKSPACE, requirement.getId()).getCompletedAt());
    }

    @Test
    void sameIssueImportedTwiceYieldsSingleRequirement() {
        var first = requirements.importIssue(WORKSPACE,
                new RequirementService.IssueImport("github", "octo/repo#42", null, "Fix", null, OWNER));
        var second = requirements.importIssue(WORKSPACE,
                new RequirementService.IssueImport("github", "octo/repo#42", null, "Fix", null, OWNER));

        assertEquals(first.getId(), second.getId());
        assertEquals(1L, links.selectCount(new LambdaQueryWrapper<RequirementIssueLinkEntity>()
                .eq(RequirementIssueLinkEntity::getWorkspaceId, WORKSPACE)
                .eq(RequirementIssueLinkEntity::getExternalId, "octo/repo#42")));
    }

    @Test
    void mergedRunDeliveriesUnblockMrGate() {
        RequirementEntity requirement = manualRequirement();
        createProject(1L, "svc-a");
        var delivery = deliveryService.open(WORKSPACE, requirement.getId(),
                new RequirementDeliveryService.DeliveryRequest(1L, "feat/r", "main", "A", null, RUN), OWNER, false);

        gates.create(AGENT, WORKSPACE, new AgentQualityGateService.GateDefinition(
                "mr-gate", "mr", "before_publish", "reject", "run", null, 60, true, 0));

        List<RunDeliveryPort.DeliveryState> before = deliveryService.deliveriesForRun(WORKSPACE, RUN);
        assertEquals(1, before.size());
        assertFalse(before.get(0).merged());
        GateDecision blocked = evaluator.evaluate(lease(), step(), "before_publish");
        assertTrue(blocked.blocked());
        assertTrue(blocked.message().contains("open=1"), blocked.message());

        stub.merge(delivery.getPrNumber());
        deliveryService.sync(WORKSPACE, requirement.getId());

        GateDecision passed = evaluator.evaluate(lease(), step(), "before_publish");
        assertFalse(passed.blocked());
    }

    private RequirementEntity manualRequirement() {
        return requirements.create(WORKSPACE, OWNER,
                new RequirementService.RequirementDraft("Ship", null, null, "manual", null, null));
    }

    private void createProject(long id, String slug) {
        CodeProjectEntity project = new CodeProjectEntity();
        project.setId(id);
        project.setBusinessDomainId(1L);
        project.setName(slug);
        project.setSlug(slug);
        project.setProvider("stub");
        project.setProviderProjectRef("org/" + slug);
        project.setRepoUrl("https://stub/" + slug);
        project.setVcs("git");
        project.setEnabled(1);
        project.setDeleted(0);
        LocalDateTime now = LocalDateTime.now();
        project.setCreateTime(now);
        project.setUpdateTime(now);
        projects.insert(project);
    }

    private static WorkflowLease lease() {
        return new WorkflowLease(RUN, WORKSPACE, "owner", 1L, Instant.now().plusSeconds(3600));
    }

    private static WorkflowStep step() {
        return new WorkflowStep("publish", "builder", AGENT, "prompt",
                new StepMode.Agent(), 60, null, "out", "text");
    }

    @TestConfiguration
    static class AcceptanceStubConfig {
        @Bean
        AcceptanceStubProvider acceptanceStubProvider() {
            return new AcceptanceStubProvider();
        }
    }

    static final class AcceptanceStubProvider implements PullRequestProvider {

        private final AtomicInteger next = new AtomicInteger(500);
        private final Map<Integer, Boolean> merged = new ConcurrentHashMap<>();

        @Override
        public String name() {
            return "stub";
        }

        @Override
        public PullRequestResult create(CodeProjectEntity project, PullRequestSpec spec, String token) {
            int number = next.incrementAndGet();
            merged.put(number, false);
            return PullRequestResult.ok(number, "https://stub/pr/" + number);
        }

        @Override
        public PullRequestStatus status(CodeProjectEntity project, int number, String token) {
            boolean isMerged = merged.getOrDefault(number, false);
            return PullRequestStatus.ok(isMerged ? "merged" : "open", isMerged, null,
                    "https://stub/pr/" + number);
        }

        void merge(int number) {
            merged.put(number, true);
        }

        void mergeAll() {
            merged.replaceAll((number, ignored) -> true);
        }

        void reset() {
            next.set(500);
            merged.clear();
        }
    }
}
