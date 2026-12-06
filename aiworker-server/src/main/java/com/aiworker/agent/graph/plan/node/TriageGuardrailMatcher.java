package com.aiworker.agent.graph.plan.node;

import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Applies the externally configured triage guardrails. No rule text is defined
 * here; all phrases/patterns come from {@link TriageGuardrailProperties}.
 */
public final class TriageGuardrailMatcher {

    private final List<Pattern> goalRequiresExecution;
    private final List<Pattern> answerPromisesAction;
    private final List<Pattern> answerSoftRefusal;
    private final List<Pattern> selfIdentity;
    private final Pattern memoryContextBlock;
    private final Pattern memoryContextTag;
    private final String cronTaskMarker;
    private final String followupMarker;

    public TriageGuardrailMatcher(TriageGuardrailProperties props) {
        this.goalRequiresExecution = compile(props.getGoalRequiresExecutionPatterns());
        this.answerPromisesAction = compile(props.getAnswerPromisesActionPatterns());
        this.answerSoftRefusal = compile(props.getAnswerSoftRefusalPatterns());
        this.selfIdentity = compile(props.getSelfIdentityPatterns());
        this.memoryContextBlock = Pattern.compile(props.getMemoryContextBlockPattern(), Pattern.CASE_INSENSITIVE);
        this.memoryContextTag = Pattern.compile(props.getMemoryContextTagPattern(), Pattern.CASE_INSENSITIVE);
        this.cronTaskMarker = props.getCronTaskMarker();
        this.followupMarker = props.getFollowupMarker();
    }

    public static TriageGuardrailMatcher defaults() {
        return new TriageGuardrailMatcher(TriageGuardrailProperties.defaults());
    }

    private static List<Pattern> compile(List<String> patterns) {
        return patterns.stream()
                .map(p -> Pattern.compile(p, Pattern.CASE_INSENSITIVE))
                .collect(Collectors.toList());
    }

    private static boolean matchesAny(List<Pattern> patterns, String text) {
        return text != null && patterns.stream().anyMatch(p -> p.matcher(text).find());
    }

    public boolean shouldOverrideDirectAnswer(String goal, String directAnswer) {
        String userAsk = stripInjectedContext(goal);
        return matchesAny(goalRequiresExecution, userAsk)
                || matchesAny(answerPromisesAction, directAnswer)
                || matchesAny(answerSoftRefusal, directAnswer);
    }

    public boolean isSelfIdentityQuestion(String goal) {
        return matchesAny(selfIdentity, stripInjectedContext(goal));
    }

    public String stripInjectedContext(String goal) {
        if (goal == null) return null;
        String s = memoryContextBlock.matcher(goal).replaceAll("");
        s = memoryContextTag.matcher(s).replaceAll("");
        int task = s.lastIndexOf(cronTaskMarker);
        if (task >= 0) {
            s = s.substring(task + cronTaskMarker.length());
        }
        int followup = s.indexOf(followupMarker);
        if (followup >= 0) {
            s = s.substring(0, followup);
        }
        s = s.strip();
        return s.isEmpty() ? goal.strip() : s;
    }
}
