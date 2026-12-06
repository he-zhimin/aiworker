package com.aiworker.domain.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.ArrayList;
import java.util.List;

/**
 * Business-domain provisioning config.
 *
 * <pre>
 * aiworker:
 *   business-domain:
 *     agent-prompt-template: "你是{domain}业务域的{role}。..."   # {domain}/{role} 占位符
 *     agents:                                  # 一键建域时默认创建的员工；加员工只改这里
 *       - role: 需求梳理员工
 *         agent-type: plan_execute             # react | plan_execute
 * </pre>
 *
 * <p>There is deliberately no code-level default for {@link #agents}: the
 * YAML section is the single source of truth, so adding an employee role never
 * needs a Java change. A provisioning call that finds an empty roster fails
 * with an actionable error instead of silently hiring the wrong people.
 *
 * <p>Business domains themselves are never seeded at startup — they are
 * created explicitly through {@code POST /api/v1/business-domains/provision}
 * (mirroring the upstream project, whose demo data lives only in the
 * {@code db/data-*.sql} bootstrap scripts).
 */
@ConfigurationProperties(prefix = "aiworker.business-domain")
public class BusinessDomainProperties {

    private String agentPromptTemplate =
            "你是{domain}业务域的{role}。工作前先检索平台知识库(存量代码/历史需求/历史方案),基于存量资产输出,不得编造不存在的模块。";

    private List<AgentRole> agents = new ArrayList<>();

    public String getAgentPromptTemplate() { return agentPromptTemplate; }
    public void setAgentPromptTemplate(String agentPromptTemplate) { this.agentPromptTemplate = agentPromptTemplate; }

    public List<AgentRole> getAgents() { return agents; }
    public void setAgents(List<AgentRole> agents) { this.agents = agents == null ? new ArrayList<>() : agents; }

    /** One employee role created inside a business domain. */
    public static class AgentRole {
        private String role;
        private String agentType;

        public AgentRole() {
        }

        public AgentRole(String role, String agentType) {
            this.role = role;
            this.agentType = agentType;
        }

        public String getRole() { return role; }
        public void setRole(String role) { this.role = role; }

        public String getAgentType() { return agentType; }
        public void setAgentType(String agentType) { this.agentType = agentType; }
    }
}