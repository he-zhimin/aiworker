package com.aiworker.requirement;

import com.aiworker.codeproject.model.CodeProjectEntity;
import com.aiworker.codeproject.repository.CodeProjectMapper;
import com.aiworker.domain.model.BusinessDomainEntity;
import com.aiworker.domain.repository.BusinessDomainMapper;
import com.aiworker.exception.aiworkerException;
import com.aiworker.requirement.model.RequirementEntity;
import com.aiworker.requirement.model.RequirementIssueLinkEntity;
import com.aiworker.requirement.repository.RequirementIssueLinkMapper;
import com.aiworker.requirement.repository.RequirementMapper;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.TestPropertySource;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@TestPropertySource(properties = {
        "spring.datasource.url=jdbc:h2:mem:req_${random.uuid};MODE=MySQL;DATABASE_TO_LOWER=TRUE;CASE_INSENSITIVE_IDENTIFIERS=TRUE;DB_CLOSE_DELAY=-1",
        "spring.ai.dashscope.api-key=test-key",
        "spring.main.web-application-type=none",
        "aiworker.jwt.secret=requirement-it-secret-0123456789",
        "aiworker.workflow.trigger.async-dispatch=false"
})
class RequirementServiceTest {

    @Autowired
    RequirementService requirements;

    @Autowired
    RequirementIssueLinkMapper links;

    @Autowired
    RequirementMapper requirementMapper;

    @Autowired
    CodeProjectMapper projects;

    @Autowired
    BusinessDomainMapper domains;

    @BeforeEach
    void clean() {
        links.delete(null);
        requirementMapper.delete(null);
        projects.delete(null);
        domains.delete(null);
    }

    @Test
    void projectFromAnotherWorkspaceIsRejectedOnCreate() {
        insertDomain(31L, 100L);
        insertProject(41L, 31L);

        aiworkerException error = assertThrows(aiworkerException.class,
                () -> requirements.create(99L, 7L,
                        new RequirementService.RequirementDraft("T", null, 41L, "manual", null, null)));

        assertEquals(404, error.getCode());
        assertTrue(error.getMessage().contains("projectId=41"), error.getMessage());
        assertTrue(error.getMessage().contains("workspaceId=99"), error.getMessage());
    }

    @Test
    void projectInWorkspaceIsAcceptedOnCreate() {
        insertDomain(32L, 99L);
        insertProject(42L, 32L);

        RequirementEntity created = requirements.create(99L, 7L,
                new RequirementService.RequirementDraft("T", null, 42L, "manual", null, null));

        assertEquals(42L, created.getProjectId());
    }

    @Test
    void importIssueIsIdempotentPerWorkspaceAndSource() {
        var first = requirements.importIssue(99L,
                new RequirementService.IssueImport("github", "octo/repo#42", "https://x/42", "Fix", "body", 7L));
        var second = requirements.importIssue(99L,
                new RequirementService.IssueImport("github", "octo/repo#42", "https://x/42", "Fix", "body", 7L));

        assertEquals(first.getId(), second.getId());
        assertEquals(1L, links.selectCount(new LambdaQueryWrapper<RequirementIssueLinkEntity>()
                .eq(RequirementIssueLinkEntity::getWorkspaceId, 99L)
                .eq(RequirementIssueLinkEntity::getExternalId, "octo/repo#42")));
        assertEquals("open", first.getStatus());
        assertEquals("github_issue", first.getSource());
    }

    @Test
    void sameExternalIdInAnotherWorkspaceIsIndependent() {
        var a = requirements.importIssue(99L, new RequirementService.IssueImport(
                "github", "octo/repo#7", null, "A", null, null));
        var b = requirements.importIssue(100L, new RequirementService.IssueImport(
                "github", "octo/repo#7", null, "B", null, null));

        assertNotEquals(a.getId(), b.getId());
    }

    @Test
    void crossWorkspaceRequirementIsNotFoundWithIds() {
        var created = requirements.create(99L, 7L,
                new RequirementService.RequirementDraft("T", null, null, "manual", null, null));

        var error = assertThrows(aiworkerException.class, () -> requirements.require(100L, created.getId()));

        assertTrue(error.getMessage().contains("requirementId=" + created.getId()));
        assertTrue(error.getMessage().contains("workspaceId=100"));
    }

    @Test
    void onlyOwnerOrAdminCanManage() {
        var created = requirements.create(99L, 7L,
                new RequirementService.RequirementDraft("T", null, null, "manual", null, null));

        aiworkerException denied = assertThrows(aiworkerException.class,
                () -> requirements.requireManage(created, 8L, false));
        assertEquals(403, denied.getCode());
        assertTrue(denied.getMessage().contains("ownerId=7"));
        assertTrue(denied.getMessage().contains("actorId=8"));

        requirements.requireManage(created, 7L, false);
        requirements.requireManage(created, 8L, true);
    }

    @Test
    void linkConversationRecordsIdAndRejectsConflictingLink() {
        var created = requirements.create(99L, 7L,
                new RequirementService.RequirementDraft("T", null, null, "conversation", null, null));

        var linked = requirements.linkConversation(99L, created.getId(), 500L);
        assertEquals(500L, linked.getConversationId());

        var error = assertThrows(aiworkerException.class,
                () -> requirements.linkConversation(99L, created.getId(), 501L));
        assertTrue(error.getMessage().contains("conversationId=501"));
    }

    @Test
    void importIssueRejectsUnsupportedSourceAndBlankTitle() {
        var badSource = assertThrows(aiworkerException.class,
                () -> requirements.importIssue(99L,
                        new RequirementService.IssueImport("jira", "X-1", null, "T", null, null)));
        assertTrue(badSource.getMessage().contains("source=jira"));

        var blankTitle = assertThrows(aiworkerException.class,
                () -> requirements.importIssue(99L,
                        new RequirementService.IssueImport("github", "octo/repo#9", null, " ", null, null)));
        assertTrue(blankTitle.getMessage().contains("title"));
    }

    @Test
    void listFiltersByWorkspaceAndStatus() {
        var open = requirements.create(99L, 7L,
                new RequirementService.RequirementDraft("open one", null, null, "manual", null, null));
        requirements.create(100L, 7L,
                new RequirementService.RequirementDraft("other ws", null, null, "manual", null, null));

        var rows = requirements.list(99L, "open");

        assertEquals(1, rows.size());
        assertEquals(open.getId(), rows.get(0).getId());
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

    private void insertProject(long id, long domainId) {
        CodeProjectEntity project = new CodeProjectEntity();
        project.setId(id);
        project.setBusinessDomainId(domainId);
        project.setName("project-" + id);
        project.setSlug("project-" + id);
        project.setEnabled(1);
        project.setDeleted(0);
        projects.insert(project);
    }
}
