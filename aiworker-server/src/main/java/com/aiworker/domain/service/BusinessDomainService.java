package com.aiworker.domain.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import com.aiworker.agent.AgentService;
import com.aiworker.agent.binding.service.AgentBindingService;
import com.aiworker.agent.model.AgentEntity;
import com.aiworker.codeproject.model.CodeProjectEntity;
import com.aiworker.codeproject.service.CodeProjectService;
import com.aiworker.domain.config.BusinessDomainProperties;
import com.aiworker.domain.model.BusinessDomainEntity;
import com.aiworker.domain.repository.BusinessDomainMapper;
import com.aiworker.exception.aiworkerException;
import com.aiworker.wiki.service.WikiKnowledgeBaseService;
import com.aiworker.workspace.core.model.WorkspaceEntity;
import com.aiworker.workspace.core.service.WorkspaceService;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

@Service
@RequiredArgsConstructor
@EnableConfigurationProperties(BusinessDomainProperties.class)
public class BusinessDomainService {

    private static final String AGENT_TYPE_REACT = "react";
    private static final String AGENT_TYPE_PLAN_EXECUTE = "plan_execute";

    private final BusinessDomainMapper mapper;
    private final WorkspaceService workspaceService;
    private final WikiKnowledgeBaseService wikiKnowledgeBaseService;
    private final AgentService agentService;
    private final AgentBindingService agentBindingService;
    private final CodeProjectService codeProjectService;
    private final BusinessDomainProperties properties;

    /** 一键建域:使用配置中的默认员工清单。 */
    @Transactional
    public BusinessDomainEntity provision(
            String name, String slug, String description,
            String codeDir, String gitRepoUrl, String baseBranch,
            int concurrency, BigDecimal unitPricePerM, Long creatorUserId) {
        return provision(name, slug, description, codeDir, gitRepoUrl, baseBranch,
                concurrency, unitPricePerM, creatorUserId, null);
    }

    /**
     * 一键建域:幂等,同名(slug)域已存在则抛错。整体一个事务。
     *
     * @param agents 本次建域要创建的员工;为空时回退到
     *               {@code aiworker.business-domain.agents} 配置。
     */
    @Transactional
    public BusinessDomainEntity provision(
            String name, String slug, String description,
            String codeDir, String gitRepoUrl, String baseBranch,
            int concurrency, BigDecimal unitPricePerM, Long creatorUserId,
            List<BusinessDomainProperties.AgentRole> agents) {

        if (findBySlug(slug) != null) {
            throw new aiworkerException("business domain already exists: " + slug);
        }
        List<BusinessDomainProperties.AgentRole> roster = resolveRoster(agents, slug);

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

        // 3. 写域配置（先落库拿到 id，员工与项目档案都要引用它）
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

        // 4. 建域员工并绑定两个知识库；同时写入业务域归属，
        //    代码类工具据此解析默认项目档案。
        for (BusinessDomainProperties.AgentRole roleSpec : roster) {
            String role = roleSpec.getRole().trim();
            AgentEntity agent = new AgentEntity();
            agent.setName(name + "-" + role);
            agent.setDescription(role + "(" + name + " 域)");
            agent.setAgentType(roleSpec.getAgentType());
            agent.setSystemPrompt(renderPrompt(name, role));
            agent.setWorkspaceId(wsId);
            agent.setBusinessDomainId(domain.getId());
            agent.setCreatorUserId(creatorUserId);
            agent.setPrimaryKbId(codeKbId);
            AgentEntity created = agentService.createAgent(agent);
            agentBindingService.setKbBindings(created.getId(), List.of(codeKbId, reqKbId));
        }

        // 5. 建域时若提供了仓库/代码目录，顺带生成默认项目档案，
        //    让工具无需额外配置即可工作；工具链/构建方式仍由部署侧通过项目 API 补齐。
        if ((codeDir != null && !codeDir.isBlank()) || (gitRepoUrl != null && !gitRepoUrl.isBlank())) {
            CodeProjectEntity project = new CodeProjectEntity();
            project.setBusinessDomainId(domain.getId());
            project.setName(name);
            project.setSlug("default");
            project.setIsDefault(true);
            project.setLocalPath(codeDir);
            project.setRepoUrl(gitRepoUrl);
            project.setVcs(gitRepoUrl != null && !gitRepoUrl.isBlank() ? "git" : "none");
            project.setDefaultBranch(baseBranch);
            codeProjectService.create(project);
        }
        return domain;
    }

    /**
     * Validate and normalize the roster. Request-level roles win over the
     * configured defaults so an operator can add employees for one domain
     * without touching config (and vice versa).
     */
    private List<BusinessDomainProperties.AgentRole> resolveRoster(
            List<BusinessDomainProperties.AgentRole> requested, String slug) {
        List<BusinessDomainProperties.AgentRole> source =
                requested == null || requested.isEmpty() ? properties.getAgents() : requested;
        if (source == null || source.isEmpty()) {
            throw new aiworkerException("业务域 " + slug + " 没有可创建的员工：请配置 aiworker.business-domain.agents，"
                    + "或在 provision 请求的 agents 字段中传入 {role, agentType}");
        }

        List<BusinessDomainProperties.AgentRole> roster = new ArrayList<>(source.size());
        Set<String> seen = new HashSet<>();
        for (BusinessDomainProperties.AgentRole spec : source) {
            String role = spec == null || spec.getRole() == null ? null : spec.getRole().trim();
            if (role == null || role.isEmpty()) {
                throw new aiworkerException("业务域 " + slug + " 的员工角色为空：请填写 role");
            }
            if (!seen.add(role)) {
                throw new aiworkerException("业务域 " + slug + " 的员工角色重复：" + role);
            }
            String agentType = spec.getAgentType() == null ? "" : spec.getAgentType().trim();
            if (agentType.isEmpty()) {
                agentType = AGENT_TYPE_REACT;
            } else if (!AGENT_TYPE_REACT.equals(agentType) && !AGENT_TYPE_PLAN_EXECUTE.equals(agentType)) {
                throw new aiworkerException("业务域 " + slug + " 的员工 " + role + " 使用了未知 agentType：" + agentType
                        + "（允许 react / plan_execute）");
            }
            roster.add(new BusinessDomainProperties.AgentRole(role, agentType));
        }
        return roster;
    }

    private String renderPrompt(String domainName, String role) {
        String template = properties.getAgentPromptTemplate();
        if (template == null || template.isBlank()) {
            template = "你是{domain}业务域的{role}。";
        }
        return template.replace("{domain}", domainName).replace("{role}", role);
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