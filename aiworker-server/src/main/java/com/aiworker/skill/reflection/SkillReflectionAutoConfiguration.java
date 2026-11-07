package com.aiworker.skill.reflection;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

/**
 * Registers configuration for the out-of-band skill reflection service.
 *
 * @author aiworker Team
 */
@Configuration
@EnableConfigurationProperties(SkillReflectionProperties.class)
public class SkillReflectionAutoConfiguration {
}
