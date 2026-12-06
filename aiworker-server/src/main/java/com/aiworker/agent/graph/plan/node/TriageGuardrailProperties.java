package com.aiworker.agent.graph.plan.node;

import org.springframework.core.io.ClassPathResource;
import org.springframework.util.StringUtils;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.Properties;
import java.util.stream.Collectors;

/**
 * Externalized rule set for the plan triage guardrails.
 * <p>
 * No business-domain phrase lives in Java code. Deployments can provide their
 * own {@code triage-guardrails.properties} on the classpath (or set the JVM
 * system properties below) to support other languages/working domains.
 */
public final class TriageGuardrailProperties {

    private static final String RESOURCE = "triage-guardrails.properties";
    private static volatile TriageGuardrailProperties defaults;

    private final List<String> goalRequiresExecutionPatterns;
    private final List<String> answerPromisesActionPatterns;
    private final List<String> answerSoftRefusalPatterns;
    private final List<String> selfIdentityPatterns;
    private final String memoryContextBlockPattern;
    private final String memoryContextTagPattern;
    private final String cronTaskMarker;
    private final String followupMarker;

    public TriageGuardrailProperties(
            List<String> goalRequiresExecutionPatterns,
            List<String> answerPromisesActionPatterns,
            List<String> answerSoftRefusalPatterns,
            List<String> selfIdentityPatterns,
            String memoryContextBlockPattern,
            String memoryContextTagPattern,
            String cronTaskMarker,
            String followupMarker) {
        this.goalRequiresExecutionPatterns = List.copyOf(goalRequiresExecutionPatterns);
        this.answerPromisesActionPatterns = List.copyOf(answerPromisesActionPatterns);
        this.answerSoftRefusalPatterns = List.copyOf(answerSoftRefusalPatterns);
        this.selfIdentityPatterns = List.copyOf(selfIdentityPatterns);
        this.memoryContextBlockPattern = memoryContextBlockPattern;
        this.memoryContextTagPattern = memoryContextTagPattern;
        this.cronTaskMarker = cronTaskMarker;
        this.followupMarker = followupMarker;
    }

    public static TriageGuardrailProperties defaults() {
        if (defaults == null) {
            synchronized (TriageGuardrailProperties.class) {
                if (defaults == null) {
                    defaults = load();
                }
            }
        }
        return defaults;
    }

    private static TriageGuardrailProperties load() {
        Properties props = new Properties();
        ClassPathResource resource = new ClassPathResource(RESOURCE);
        try (InputStream in = resource.getInputStream();
             InputStreamReader reader = new InputStreamReader(in, StandardCharsets.UTF_8)) {
            props.load(reader);
        } catch (IOException e) {
            throw new IllegalStateException("Missing required triage guardrail config: " + RESOURCE, e);
        }
        return new TriageGuardrailProperties(
                list(props, "goal-requires-execution-patterns"),
                list(props, "answer-promises-action-patterns"),
                list(props, "answer-soft-refusal-patterns"),
                list(props, "self-identity-patterns"),
                value(props, "memory-context-block-pattern"),
                value(props, "memory-context-tag-pattern"),
                value(props, "cron-task-marker"),
                value(props, "followup-marker"));
    }

    private static String value(Properties props, String key) {
        String override = System.getProperty("aiworker.triage." + key);
        if (StringUtils.hasText(override)) return override;
        String value = props.getProperty(key);
        if (!StringUtils.hasText(value)) {
            throw new IllegalStateException("Missing triage guardrail key: " + key);
        }
        return value.trim();
    }

    private static List<String> list(Properties props, String key) {
        String raw = value(props, key);
        // Regex rules may contain counted closures like {0,12}, so a comma is not
        // a safe separator. Use an explicit sentinel that cannot appear in a regex.
        return Arrays.stream(raw.split(";;;", -1))
                .map(String::trim)
                .filter(StringUtils::hasText)
                .collect(Collectors.toList());
    }

    public List<String> getGoalRequiresExecutionPatterns() { return goalRequiresExecutionPatterns; }
    public List<String> getAnswerPromisesActionPatterns() { return answerPromisesActionPatterns; }
    public List<String> getAnswerSoftRefusalPatterns() { return answerSoftRefusalPatterns; }
    public List<String> getSelfIdentityPatterns() { return selfIdentityPatterns; }
    public String getMemoryContextBlockPattern() { return memoryContextBlockPattern; }
    public String getMemoryContextTagPattern() { return memoryContextTagPattern; }
    public String getCronTaskMarker() { return cronTaskMarker; }
    public String getFollowupMarker() { return followupMarker; }
}
