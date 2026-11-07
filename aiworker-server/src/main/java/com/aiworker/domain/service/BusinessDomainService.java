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
            agent.setSystemPrompt("你是" + name + "业务域的" + role + "。工作前先检索平台知识库(存量代码/历史需求/历史方案),基于存量资产输出,不得编造不存在的模块。");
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
}