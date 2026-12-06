package com.aiworker.domain.config;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

class BusinessDomainPropertiesTest {

    @Test
    @DisplayName("binds agent roster from kebab-case config keys")
    void bindsAgents() {
        MapConfigurationPropertySource source = new MapConfigurationPropertySource(Map.of(
                "aiworker.business-domain.agents[0].role", "测试员工",
                "aiworker.business-domain.agents[0].agent-type", "react",
                "aiworker.business-domain.agents[1].role", "评审员工",
                "aiworker.business-domain.agents[1].agent-type", "plan_execute"));

        BusinessDomainProperties props = new Binder(source)
                .bind("aiworker.business-domain", Bindable.of(BusinessDomainProperties.class))
                .get();

        assertEquals(2, props.getAgents().size());
        assertEquals("测试员工", props.getAgents().get(0).getRole());
        assertEquals("react", props.getAgents().get(0).getAgentType());
        assertEquals("评审员工", props.getAgents().get(1).getRole());
        assertEquals("plan_execute", props.getAgents().get(1).getAgentType());
        assertNotNull(props.getAgentPromptTemplate());
    }
}