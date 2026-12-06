package com.aiworker.agent.delegation;

import com.aiworker.agent.model.AgentEntity;
import com.aiworker.team.model.AgentTeamMemberEntity;
import com.aiworker.team.repository.AgentTeamMemberMapper;
import com.aiworker.agent.delegation.DelegationBoundaryService.Decision;
import com.aiworker.agent.delegation.DelegationBoundaryService.Outcome;
import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class DelegationBoundaryServiceTest {

    private AgentTeamMemberMapper memberMapper;
    private DelegationBoundaryService service;

    @BeforeAll
    static void initMyBatisPlusCache() {
        MapperBuilderAssistant assistant = new MapperBuilderAssistant(new MybatisConfiguration(), "");
        TableInfoHelper.initTableInfo(assistant, AgentEntity.class);
        TableInfoHelper.initTableInfo(assistant, AgentTeamMemberEntity.class);
    }

    @BeforeEach
    void setUp() {
        memberMapper = mock(AgentTeamMemberMapper.class);
        service = new DelegationBoundaryService(memberMapper);
        ReflectionTestUtils.setField(service, "crossTeamPolicy", "deny");
        ReflectionTestUtils.setField(service, "crossTeamAllowlist", List.of());
    }

    private static AgentEntity agent(long id, String name, long workspaceId) {
        AgentEntity a = new AgentEntity();
        a.setId(id);
        a.setName(name);
        a.setWorkspaceId(workspaceId);
        a.setEnabled(true);
        return a;
    }

    private static AgentTeamMemberEntity member(long agentId, long teamId) {
        AgentTeamMemberEntity m = new AgentTeamMemberEntity();
        m.setAgentId(agentId);
        m.setTeamId(teamId);
        return m;
    }

    @Test
    void sameTeamIsAllowed() {
        when(memberMapper.selectList(any())).thenReturn(List.of(member(1L, 100L), member(2L, 100L)));

        Decision d = service.evaluate(agent(1L, "需求处理员工", 1L), agent(2L, "方案设计员工", 1L));

        assertThat(d.allowed()).isTrue();
        assertThat(d.outcome()).isEqualTo(Outcome.SAME_TEAM);
    }

    @Test
    void crossTeamIsDeniedByDefault() {
        when(memberMapper.selectList(any())).thenReturn(List.of(member(1L, 100L), member(2L, 200L)));

        Decision d = service.evaluate(agent(1L, "需求处理员工", 1L), agent(2L, "方案设计员工", 1L));

        assertThat(d.allowed()).isFalse();
        assertThat(d.outcome()).isEqualTo(Outcome.CROSS_TEAM_DENIED);
    }

    @Test
    void agentsWithoutTeamsAreTreatedAsCrossTeam() {
        when(memberMapper.selectList(any())).thenReturn(List.of());

        Decision d = service.evaluate(agent(1L, "需求处理员工", 1L), agent(2L, "方案设计员工", 1L));

        assertThat(d.allowed()).isFalse();
        assertThat(d.outcome()).isEqualTo(Outcome.CROSS_TEAM_DENIED);
    }

    @Test
    void allowlistPermitsCrossTeamPair() {
        when(memberMapper.selectList(any())).thenReturn(List.of());
        ReflectionTestUtils.setField(service, "crossTeamAllowlist",
                List.of(" 需求处理员工 -> 方案设计员工 "));

        Decision d = service.evaluate(agent(1L, "需求处理员工", 1L), agent(2L, "方案设计员工", 1L));

        assertThat(d.allowed()).isTrue();
        assertThat(d.outcome()).isEqualTo(Outcome.WHITELISTED);
    }

    @Test
    void policyAllowRestoresOpenDelegation() {
        when(memberMapper.selectList(any())).thenReturn(List.of());
        ReflectionTestUtils.setField(service, "crossTeamPolicy", "allow");

        Decision d = service.evaluate(agent(1L, "a", 1L), agent(2L, "b", 1L));

        assertThat(d.allowed()).isTrue();
        assertThat(d.outcome()).isEqualTo(Outcome.CROSS_TEAM_ALLOWED);
    }

    @Test
    void selfDelegationIsAlwaysDeniedEvenWithPolicyAllow() {
        when(memberMapper.selectList(any())).thenReturn(List.of());
        ReflectionTestUtils.setField(service, "crossTeamPolicy", "allow");

        Decision d = service.evaluate(agent(1L, "a", 1L), agent(1L, "a", 1L));

        assertThat(d.allowed()).isFalse();
        assertThat(d.outcome()).isEqualTo(Outcome.SELF_DENIED);
    }

    @Test
    void crossWorkspaceIsDeniedEvenWithPolicyAllow() {
        when(memberMapper.selectList(any())).thenReturn(List.of());
        ReflectionTestUtils.setField(service, "crossTeamPolicy", "allow");

        Decision d = service.evaluate(agent(1L, "a", 1L), agent(2L, "b", 2L));

        assertThat(d.allowed()).isFalse();
        assertThat(d.outcome()).isEqualTo(Outcome.WORKSPACE_DENIED);
    }

    @Test
    void unknownCallerIsAllowed() {
        Decision d = service.evaluate(null, agent(2L, "b", 1L));

        assertThat(d.allowed()).isTrue();
        assertThat(d.outcome()).isEqualTo(Outcome.UNVERIFIED_CALLER);
    }

    @Test
    void teamLookupFailureFailsClosed() {
        when(memberMapper.selectList(any())).thenThrow(new RuntimeException("db down"));

        Decision d = service.evaluate(agent(1L, "a", 1L), agent(2L, "b", 1L));

        assertThat(d.allowed()).isFalse();
        assertThat(d.outcome()).isEqualTo(Outcome.CROSS_TEAM_DENIED);
    }

    @Test
    void filterVisibleHidesCrossTeamTargets() {
        when(memberMapper.selectList(any())).thenReturn(List.of(member(1L, 100L), member(2L, 100L)));
        AgentEntity caller = agent(1L, "a", 1L);

        List<AgentEntity> visible = service.filterVisible(caller, List.of(
                agent(2L, "same-team", 1L),
                agent(3L, "other-team", 1L),
                caller));

        assertThat(visible).extracting(AgentEntity::getName).containsExactly("same-team");
    }
}