package com.aiworker.requirement;

import com.aiworker.codeproject.model.CodeProjectEntity;
import com.aiworker.codeproject.pr.PullRequestProvider;
import com.aiworker.codeproject.pr.PullRequestResult;
import com.aiworker.codeproject.pr.PullRequestSpec;
import com.aiworker.codeproject.pr.PullRequestStatus;
import com.aiworker.codeproject.repository.CodeProjectMapper;
import com.aiworker.domain.model.BusinessDomainEntity;
import com.aiworker.domain.repository.BusinessDomainMapper;
import com.aiworker.exception.aiworkerException;
import com.aiworker.requirement.model.RequirementDeliveryEntity;
import com.aiworker.requirement.repository.RequirementDeliveryMapper;
import com.aiworker.requirement.repository.RequirementIssueLinkMapper;
import com.aiworker.requirement.repository.RequirementMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.TestPropertySource;

import java.time.LocalDateTime;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@TestPropertySource(properties = {
        "spring.datasource.url=jdbc:h2:mem:req_delivery_${random.uuid};MODE=MySQL;DATABASE_TO_LOWER=TRUE;CASE_INSENSITIVE_IDENTIFIERS=TRUE;DB_CLOSE_DELAY=-1",
        "spring.ai.dashscope.api-key=test-key",
        "spring.main.web-application-type=none",
        "aiworker.jwt.secret=requirement-delivery-it-secret-0123456789",
        "aiworker.workflow.trigger.async-dispatch=false"
})
@Import(RequirementDeliveryServiceTest.StubPrConfig.class)
class RequirementDeliveryServiceTest {

    @Autowired
    RequirementService requirements;

    @Autowired
    RequirementDeliveryService deliveryService;

    @Autowired
    RequirementDeliveryMapper deliveries;

    @Autowired
    RequirementMapper requirementMapper;

    @Autowired
    RequirementIssueLinkMapper links;

    @Autowired
    CodeProjectMapper projects;

    @Autowired
    BusinessDomainMapper domains;

    @Autowired
    StubPullRequestProvider stub;

    private static final Map<String, String> ENV = new ConcurrentHashMap<>();

    @BeforeEach
    void clean() {
        deliveries.delete(null);
        links.delete(null);
        requirementMapper.delete(null);
        projects.delete(null);
        domains.delete(null);
        insertDomain(1L, 99L);
        ENV.clear();
        stub.reset();
    }

    @Test
    void projectFromAnotherWorkspaceIsRejected() {
        insertDomain(2L, 100L);
        createProject(3L, "git-other", "org/other", 2L);
        var requirement = manualRequirement();

        aiworkerException error = assertThrows(aiworkerException.class,
                () -> deliveryService.open(99L, requirement.getId(),
                        new RequirementDeliveryService.DeliveryRequest(3L, "feat/x", "main", "A", null, null),
                        7L, false));

        assertEquals(404, error.getCode());
        assertTrue(error.getMessage().contains("projectId=3"), error.getMessage());
        assertTrue(error.getMessage().contains("workspaceId=99"), error.getMessage());
        assertTrue(deliveryService.list(99L, requirement.getId()).isEmpty());
    }

    @Test
    void opensOneDeliveryPerRepositoryAndMarksRequirementDelivering() {
        var requirement = manualRequirement();
        createProject(1L, "git-a", "org/a");
        createProject(2L, "git-b", "org/b");

        deliveryService.open(99L, requirement.getId(),
                new RequirementDeliveryService.DeliveryRequest(1L, "feat/x", "main", "A", null, 11L), 7L, false);
        deliveryService.open(99L, requirement.getId(),
                new RequirementDeliveryService.DeliveryRequest(2L, "feat/x", "main", "B", null, 11L), 7L, false);

        assertEquals(2, deliveryService.list(99L, requirement.getId()).size());
        assertEquals("delivering", requirements.require(99L, requirement.getId()).getStatus());
    }

    @Test
    void requirementCompletesOnlyAfterEveryDeliveryMerged() {
        var requirement = manualRequirement();
        createProject(1L, "git-a", "org/a");
        createProject(2L, "git-b", "org/b");
        var first = deliveryService.open(99L, requirement.getId(),
                new RequirementDeliveryService.DeliveryRequest(1L, "feat/x", "main", "A", null, 11L), 7L, false);
        var second = deliveryService.open(99L, requirement.getId(),
                new RequirementDeliveryService.DeliveryRequest(2L, "feat/x", "main", "B", null, 11L), 7L, false);

        stub.merge(first.getPrNumber());
        var afterFirst = deliveryService.sync(99L, requirement.getId());
        assertEquals("delivering", afterFirst.requirementStatus());
        assertEquals(1, afterFirst.merged());

        stub.merge(second.getPrNumber());
        var afterSecond = deliveryService.sync(99L, requirement.getId());
        assertEquals(2, afterSecond.merged());
        assertEquals("completed", afterSecond.requirementStatus());
        assertNotNull(requirements.require(99L, requirement.getId()).getCompletedAt());
    }

    @Test
    void duplicateDeliveryForSameProjectFailsActionably() {
        var requirement = manualRequirement();
        createProject(1L, "git-a", "org/a");
        deliveryService.open(99L, requirement.getId(),
                new RequirementDeliveryService.DeliveryRequest(1L, "feat/x", "main", "A", null, null), 7L, false);

        var error = assertThrows(aiworkerException.class, () -> deliveryService.open(99L, requirement.getId(),
                new RequirementDeliveryService.DeliveryRequest(1L, "feat/y", "main", "A2", null, null), 7L, false));

        assertTrue(error.getMessage().contains("requirementId=" + requirement.getId()));
        assertTrue(error.getMessage().contains("projectId=1"));
        assertEquals(1, deliveryService.list(99L, requirement.getId()).size());
    }

    @Test
    void prCreationFailureDoesNotPersistDelivery() {
        var requirement = manualRequirement();
        createProject(1L, "git-a", "org/a");
        stub.failNext("boom");

        var error = assertThrows(aiworkerException.class, () -> deliveryService.open(99L, requirement.getId(),
                new RequirementDeliveryService.DeliveryRequest(1L, "feat/x", "main", "A", null, null), 7L, false));

        assertTrue(error.getMessage().contains("boom"));
        assertTrue(deliveryService.list(99L, requirement.getId()).isEmpty());
        assertEquals("open", requirements.require(99L, requirement.getId()).getStatus());
    }

    @Test
    void nonOwnerCannotOpenDelivery() {
        var requirement = manualRequirement();
        createProject(1L, "git-a", "org/a");

        var error = assertThrows(aiworkerException.class, () -> deliveryService.open(99L, requirement.getId(),
                new RequirementDeliveryService.DeliveryRequest(1L, "feat/x", "main", "A", null, null), 8L, false));

        assertEquals(403, error.getCode());
        assertTrue(deliveryService.list(99L, requirement.getId()).isEmpty());
    }

    @Test
    void prTokenPrefersProjectScopeOverWorkspaceAndGlobal() {
        var requirement = manualRequirement();
        createProject(1L, "git-a", "org/a");
        ENV.put("AIWORKER_PR_TOKEN_PROJECT_1", "project-token");
        ENV.put("AIWORKER_PR_TOKEN_WS_99", "ws-token");
        ENV.put("AIWORKER_PR_TOKEN", "global-token");

        deliveryService.open(99L, requirement.getId(),
                new RequirementDeliveryService.DeliveryRequest(1L, "feat/x", "main", "A", null, null), 7L, false);

        assertEquals("project-token", stub.lastToken());
    }

    @Test
    void prTokenFallsBackToWorkspaceThenGlobal() {
        var requirement = manualRequirement();
        createProject(1L, "git-a", "org/a");
        ENV.put("AIWORKER_PR_TOKEN_WS_99", "ws-token");

        deliveryService.open(99L, requirement.getId(),
                new RequirementDeliveryService.DeliveryRequest(1L, "feat/x", "main", "A", null, null), 7L, false);
        assertEquals("ws-token", stub.lastToken());
    }

    private com.aiworker.requirement.model.RequirementEntity manualRequirement() {
        return requirements.create(99L, 7L,
                new RequirementService.RequirementDraft("Ship", null, null, "manual", null, null));
    }

    private void insertDomain(long id, long workspaceId) {
        BusinessDomainEntity domain = new BusinessDomainEntity();
        domain.setId(id);
        domain.setName("domain-" + id);
        domain.setSlug("domain-" + id);
        domain.setWorkspaceId(workspaceId);
        domain.setEnabled(1);
        domain.setDeleted(0);
        domains.insert(domain);
    }

    private void createProject(long id, String slug, String providerProjectRef) {
        createProject(id, slug, providerProjectRef, 1L);
    }

    private void createProject(long id, String slug, String providerProjectRef, long domainId) {
        CodeProjectEntity project = new CodeProjectEntity();
        project.setId(id);
        project.setBusinessDomainId(domainId);
        project.setName(slug);
        project.setSlug(slug);
        project.setProvider("stub");
        project.setProviderProjectRef(providerProjectRef);
        project.setRepoUrl("https://stub/" + slug);
        project.setVcs("git");
        project.setEnabled(1);
        project.setDeleted(0);
        LocalDateTime now = LocalDateTime.now();
        project.setCreateTime(now);
        project.setUpdateTime(now);
        projects.insert(project);
    }

    @TestConfiguration
    static class StubPrConfig {
        @Bean
        StubPullRequestProvider stubPullRequestProvider() {
            return new StubPullRequestProvider();
        }

        @Bean
        @org.springframework.context.annotation.Primary
        com.aiworker.security.credentials.CredentialResolver credentialResolver() {
            return new com.aiworker.security.credentials.CredentialResolver(ENV::get);
        }
    }

    static final class StubPullRequestProvider implements PullRequestProvider {

        private final AtomicInteger next = new AtomicInteger(100);
        private final Map<Integer, Boolean> merged = new ConcurrentHashMap<>();
        private final Map<Integer, String> urls = new ConcurrentHashMap<>();
        private volatile String failNext;
        private volatile String lastToken;

        @Override
        public String name() {
            return "stub";
        }

        @Override
        public PullRequestResult create(CodeProjectEntity project, PullRequestSpec spec, String token) {
            lastToken = token;
            String failure = failNext;
            if (failure != null) {
                failNext = null;
                return PullRequestResult.failure(0, failure);
            }
            int number = next.incrementAndGet();
            merged.put(number, false);
            String url = "https://stub/pr/" + number;
            urls.put(number, url);
            return PullRequestResult.ok(number, url);
        }

        @Override
        public PullRequestStatus status(CodeProjectEntity project, int number, String token) {
            boolean isMerged = merged.getOrDefault(number, false);
            return PullRequestStatus.ok(isMerged ? "merged" : "open", isMerged,
                    isMerged ? "sha" + number : null, urls.get(number));
        }

        void merge(int number) {
            merged.put(number, true);
        }

        String lastToken() {
            return lastToken;
        }

        void failNext(String reason) {
            this.failNext = reason;
        }

        void reset() {
            next.set(100);
            merged.clear();
            urls.clear();
            failNext = null;
            lastToken = null;
        }
    }
}
