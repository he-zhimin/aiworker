package com.aiworker.skill.routine;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

/**
 * Registers configuration for routine mining.
 *
 * @author aiworker Team
 */
@Configuration
@EnableConfigurationProperties(SkillRoutineProperties.class)
public class SkillRoutineAutoConfiguration {
}
