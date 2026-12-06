package com.aiworker.agent.graph.plan.node;

import com.alibaba.cloud.ai.graph.OverAllState;
import com.alibaba.cloud.ai.graph.action.NodeAction;
import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.converter.BeanOutputConverter;
import org.springframework.util.StringUtils;
import com.aiworker.agent.AgentService;
import com.aiworker.agent.AgentToolSet;
import com.aiworker.agent.prompt.PromptLoader;
import com.aiworker.i18n.I18nService;
import com.aiworker.agent.GraphEventPublisher;
import com.aiworker.agent.model.AgentEntity;
import com.aiworker.agent.graph.NodeStreamingChatHelper;
import com.aiworker.agent.graph.plan.state.PlanStateAccessor;
import com.aiworker.agent.graph.plan.state.PlanStateKeys;
import com.aiworker.agent.graph.state.aiworkerStateKeys;
import com.aiworker.agent.context.ChatOrigin;
import com.aiworker.agent.context.ConversationWindowManager;
import com.aiworker.agent.context.RuntimeContextInjector;
import com.aiworker.goal.config.GoalProperties;
import com.aiworker.goal.model.GoalCreateRequest;
import com.aiworker.goal.model.GoalCriterion;
import com.aiworker.goal.model.GoalEntity;
import com.aiworker.goal.service.GoalService;
import com.aiworker.planning.service.PlanningService;
import com.aiworker.team.model.AgentTeamEntity;
import com.aiworker.team.service.TeamPlanBridge;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import com.aiworker.workspace.core.config.WorkspaceDefaults;

/**
 * Task triage node for the Plan-Execute graph.
 * <p>
 * Decides one of three routes for the user's goal and emits a JSON directive:
 * <ul>
 *   <li>{@code direct_answer} — pure knowledge question, no tools, no planning</li>
 *   <li>single-step plan — needs tools but a single coherent action (steps=1)</li>
 *   <li>multi-step plan — genuinely independent subtasks (2–6 steps)</li>
 * </ul>
 * When {@code needs_planning} is false the node streams the direct answer
 * through {@link NodeStreamingChatHelper} and the graph exits via
 * {@code DirectAnswerNode}. Otherwise a plan is persisted via
 * {@link PlanningService} and {@code step_execution} takes over.
 * <p>
 * The previous version forced {@code needs_planning=true} whenever any tool
 * was required, producing multi-step plans for trivial single-hop tasks.
 * The revised prompt collapses single-hop tool use into a 1-step plan so the
 * executor can handle it with one ReAct-style iteration (see RFC-008).
 */
@Slf4j
public class PlanGenerationNode implements NodeAction {

    private final ChatModel chatModel;
    private final PlanningService planningService;
    private final NodeStreamingChatHelper streamingHelper;
    private final ConversationWindowManager conversationWindowManager;
    private final AgentToolSet toolSet;
    /** Optional — auto-derive a goal from the plan. Null disables the feature (legacy/test). */
    private final GoalService goalService;
    private final GoalProperties goalProperties;
    /** Optional — advertise delegatable specialist agents to the planner and
     *  resolve per-step assignments. Null disables per-step delegation (legacy/test). */
    private final AgentService agentService;
    /** Externalized, domain-neutral triage guardrails. */
    private final TriageGuardrailMatcher guardrailMatcher;
    /** Optional — localizes inline triage fragments. Null keeps Chinese defaults. */
    private final I18nService i18n;

    /**
     * Optional — hands a team lead's plan off to the team task board and
     * resumes parked plans on later messages. Null keeps the legacy serial
     * pipeline (non-team deployments / tests).
     */
    private TeamPlanBridge teamPlanBridge;

    public void setTeamPlanBridge(TeamPlanBridge teamPlanBridge) {
        this.teamPlanBridge = teamPlanBridge;
    }

    private String tr(String key, String fallback, Object... args) {
        return i18n != null ? i18n.msg(key, args) : fallback;
    }

    /** Plan steps below this size are trivial tool tasks, not goal-worthy. */
    private static final int MIN_STEPS_FOR_AUTO_GOAL = 2;
    /** Cap the auto-derived goal title; the full request rides in the description. */
    private static final int AUTO_GOAL_TITLE_MAX = 80;

    /**
     * Structured triage result — field names use @JsonProperty to match the
     * snake_case keys the LLM is instructed to produce, so no prompt changes needed.
     */
    record TriageResult(
            @JsonProperty("needs_planning") boolean needsPlanning,
            @JsonProperty("direct_answer")  String directAnswer,
            @JsonProperty("plan_type")      String planType,
            @JsonProperty("steps")          List<String> steps,
            // Optional per-step delegation: agent names parallel to steps (same
            // order). An empty string / missing entry means "run with the parent
            // agent". Only populated when delegatable specialist agents are
            // advertised to the planner; absent for backward compatibility.
            @JsonProperty("step_agents")    List<String> stepAgents,
            // Optional per-step prerequisites, parallel to steps: each entry is
            // a comma-separated list of earlier 1-based step numbers ("" = no
            // prerequisite, may start immediately). Only requested when steps
            // hand off to a team board, where independent steps run in
            // parallel; anything invalid falls back to a sequential chain.
            @JsonProperty("step_deps")      List<String> stepDeps
    ) {}

    private static final String PLANNING_PROMPT = PromptLoader.loadPrompt("plan/planning-system");

    /**
     * All language/domain-specific guardrail phrases live in the external
     * {@code triage-guardrails.properties} resource. Production instances may
     * receive a different matcher; static helpers keep legacy call sites working.
     */
    private static final TriageGuardrailMatcher DEFAULT_GUARDRAIL = TriageGuardrailMatcher.defaults();

    /** Returns true when a direct answer must be downgraded to an executable step. */
    static boolean shouldOverrideDirectAnswer(String goal, String directAnswer) {
        return DEFAULT_GUARDRAIL.shouldOverrideDirectAnswer(goal, directAnswer);
    }

    /** Removes injected framework scaffolding from the user's actual ask. */
    static String stripInjectedContext(String goal) {
        return DEFAULT_GUARDRAIL.stripInjectedContext(goal);
    }

    /** Recovers the user request from the fully assembled agent prompt. */
    static String displayGoal(String goal) {
        if (goal == null || goal.isBlank()) {
            return goal == null ? "" : goal;
        }
        return DEFAULT_GUARDRAIL.stripInjectedContext(goal);
    }

    public PlanGenerationNode(ChatModel chatModel, PlanningService planningService,
                              NodeStreamingChatHelper streamingHelper,
                              ConversationWindowManager conversationWindowManager,
                              AgentToolSet toolSet) {
        this(chatModel, planningService, streamingHelper, conversationWindowManager, toolSet, null, null);
    }

    public PlanGenerationNode(ChatModel chatModel, PlanningService planningService,
                              NodeStreamingChatHelper streamingHelper,
                              ConversationWindowManager conversationWindowManager,
                              AgentToolSet toolSet,
                              GoalService goalService, GoalProperties goalProperties) {
        this(chatModel, planningService, streamingHelper, conversationWindowManager, toolSet,
                goalService, goalProperties, null);
    }

    public PlanGenerationNode(ChatModel chatModel, PlanningService planningService,
                              NodeStreamingChatHelper streamingHelper,
                              ConversationWindowManager conversationWindowManager,
                              AgentToolSet toolSet,
                              GoalService goalService, GoalProperties goalProperties,
                              AgentService agentService) {
        this(chatModel, planningService, streamingHelper, conversationWindowManager, toolSet,
                goalService, goalProperties, agentService, DEFAULT_GUARDRAIL, null);
    }

    public PlanGenerationNode(ChatModel chatModel, PlanningService planningService,
                              NodeStreamingChatHelper streamingHelper,
                              ConversationWindowManager conversationWindowManager,
                              AgentToolSet toolSet,
                              GoalService goalService, GoalProperties goalProperties,
                              AgentService agentService,
                              I18nService i18n) {
        this(chatModel, planningService, streamingHelper, conversationWindowManager, toolSet,
                goalService, goalProperties, agentService, DEFAULT_GUARDRAIL, i18n);
    }

    public PlanGenerationNode(ChatModel chatModel, PlanningService planningService,
                              NodeStreamingChatHelper streamingHelper,
                              ConversationWindowManager conversationWindowManager,
                              AgentToolSet toolSet,
                              GoalService goalService, GoalProperties goalProperties,
                              AgentService agentService,
                              TriageGuardrailMatcher guardrailMatcher) {
        this(chatModel, planningService, streamingHelper, conversationWindowManager, toolSet,
                goalService, goalProperties, agentService, guardrailMatcher, null);
    }

    public PlanGenerationNode(ChatModel chatModel, PlanningService planningService,
                              NodeStreamingChatHelper streamingHelper,
                              ConversationWindowManager conversationWindowManager,
                              AgentToolSet toolSet,
                              GoalService goalService, GoalProperties goalProperties,
                              AgentService agentService,
                              TriageGuardrailMatcher guardrailMatcher,
                              I18nService i18n) {
        this.chatModel = chatModel;
        this.planningService = planningService;
        this.streamingHelper = streamingHelper;
        this.conversationWindowManager = conversationWindowManager;
        this.toolSet = toolSet;
        this.goalService = goalService;
        this.goalProperties = goalProperties;
        this.agentService = agentService;
        this.guardrailMatcher = guardrailMatcher;
        this.i18n = i18n;
    }

    /**
     * @deprecated use the full-parameter constructor instead
     */
    @Deprecated
    public PlanGenerationNode(ChatModel chatModel, PlanningService planningService) {
        this(chatModel, planningService, null, null, null, null, null);
    }

    /**
     * Auto-derive a goal from a freshly-generated multi-step plan so the
     * Plan-Execute path engages the goal subsystem (the planner / step executor
     * never call {@code setGoal} themselves). The plan steps become the goal's
     * acceptance criteria — the plan IS the decomposition — so the first
     * evaluation skips the bootstrap round and judges those criteria directly.
     *
     * <p>Returns the created goal (to inject into {@code ACTIVE_GOAL} so THIS
     * run's GoalEvaluationNode picks it up) or {@code null} when not applicable:
     * feature off, fewer than {@link #MIN_STEPS_FOR_AUTO_GOAL} steps, no channel
     * context, or the conversation already has an active goal. Best-effort —
     * any failure is swallowed so planning is never blocked by goal bookkeeping.
     */
    GoalEntity maybeAutoCreateGoal(PlanStateAccessor accessor, List<String> steps) {
        if (goalService == null || goalProperties == null
                || !goalProperties.getEnabled() || !goalProperties.getAutoGoalFromPlan()) {
            return null;
        }
        if (steps == null || steps.size() < MIN_STEPS_FOR_AUTO_GOAL) {
            return null;
        }
        ChatOrigin origin = accessor.chatOrigin();
        String convId = origin.conversationId();
        if (convId == null || convId.isBlank() || origin.agentId() == null) {
            return null;
        }
        try {
            if (goalService.findActiveByConversation(convId) != null) {
                return null; // respect an existing goal (incl. re-plan passes)
            }
            String request = displayGoal(accessor.goal());
            GoalCreateRequest req = new GoalCreateRequest();
            req.setConversationId(convId);
            req.setAgentId(origin.agentId());
            req.setWorkspaceId(WorkspaceDefaults.orDefault(origin.workspaceId()));
            req.setTitle(request.isEmpty() ? "多步任务"
                    : request.length() > AUTO_GOAL_TITLE_MAX
                        ? request.substring(0, AUTO_GOAL_TITLE_MAX) : request);
            req.setDescription(request);
            List<GoalCriterion> criteria = steps.stream()
                    .filter(s -> s != null && !s.isBlank())
                    .map(s -> new GoalCriterion("", s.strip(), false, ""))
                    .collect(Collectors.toList());
            if (!criteria.isEmpty()) {
                req.setCriteria(criteria);
            }
            String username = origin.requesterId() != null && !origin.requesterId().isBlank()
                    ? origin.requesterId() : "system";
            GoalEntity created = goalService.create(req, username);
            log.info("[PlanGeneration] Auto-derived goal {} from plan ({} criteria) for conversation {}",
                    created.getId(), criteria.size(), convId);
            return created;
        } catch (Exception e) {
            log.warn("[PlanGeneration] Auto-goal-from-plan skipped (non-fatal): {}", e.toString());
            return null;
        }
    }

    /**
     * Parse the planner's step_deps (1-based step numbers, comma separated)
     * into 0-based prerequisite indices. Any irregularity — missing field,
     * length mismatch, unparseable entry, self/forward reference — falls back
     * to a sequential chain (step i depends on step i-1), which is exactly
     * the serial semantics the plan pipeline has today: dependency info is a
     * parallelism bonus, never a correctness requirement. Package-private for
     * direct unit testing.
     */
    static List<List<Integer>> parseStepDeps(List<String> stepDeps, int stepCount) {
        if (stepDeps == null || stepDeps.size() != stepCount) {
            return sequentialChain(stepCount);
        }
        List<List<Integer>> parsed = new ArrayList<>();
        for (int i = 0; i < stepCount; i++) {
            List<Integer> deps = new ArrayList<>();
            String raw = stepDeps.get(i);
            if (raw != null && !raw.isBlank()) {
                for (String part : raw.split("[,，]")) {
                    if (part.isBlank()) {
                        continue;
                    }
                    try {
                        int depIndex = Integer.parseInt(part.trim()) - 1;
                        if (depIndex < 0 || depIndex >= i) {
                            return sequentialChain(stepCount);
                        }
                        deps.add(depIndex);
                    } catch (NumberFormatException e) {
                        return sequentialChain(stepCount);
                    }
                }
            }
            parsed.add(deps);
        }
        return parsed;
    }

    private static List<List<Integer>> sequentialChain(int stepCount) {
        List<List<Integer>> chain = new ArrayList<>();
        for (int i = 0; i < stepCount; i++) {
            chain.add(i == 0 ? List.of() : List.of(i - 1));
        }
        return chain;
    }

    private static Long parseNumericAgentId(String agentId) {
        try {
            return Long.valueOf(agentId);
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * Enabled agents in the given workspace, excluding the parent (plan) agent
     * itself — these are the agents a step can be delegated to. Empty when
     * delegation is unavailable (no {@link AgentService}) or no peers exist.
     */
    private List<AgentEntity> listDelegatableAgents(Long workspaceId, String parentAgentId) {
        if (agentService == null || workspaceId == null) {
            return List.of();
        }
        try {
            return agentService.listAgentsByWorkspace(workspaceId, true).stream()
                    .filter(a -> a.getId() != null && !String.valueOf(a.getId()).equals(parentAgentId))
                    .collect(Collectors.toList());
        } catch (Exception e) {
            log.warn("[PlanGeneration] Failed to list delegatable agents (non-fatal): {}", e.toString());
            return List.of();
        }
    }

    /**
     * Map the planner's {@code step_agents} (agent names, parallel to steps) to
     * agent ids. Returns {@code null} when nothing is delegated so {@code createPlan}
     * stays on the legacy path. Names are matched case-insensitively against the
     * delegatable agents; blank / unknown / parent-agent names resolve to {@code null}
     * (that step runs with the parent agent).
     */
    private List<Long> resolveStepAgents(List<String> steps, List<String> stepAgents,
                                         Long workspaceId, String parentAgentId) {
        if (stepAgents == null || stepAgents.isEmpty() || steps == null || steps.isEmpty()) {
            return null;
        }
        List<AgentEntity> delegatable = listDelegatableAgents(workspaceId, parentAgentId);
        if (delegatable.isEmpty()) {
            return null;
        }
        Map<String, Long> byName = new HashMap<>();
        for (AgentEntity a : delegatable) {
            if (a.getName() != null) {
                byName.put(a.getName().trim().toLowerCase(), a.getId());
            }
        }
        List<Long> ids = new ArrayList<>();
        boolean any = false;
        for (int i = 0; i < steps.size(); i++) {
            String name = i < stepAgents.size() ? stepAgents.get(i) : null;
            Long id = (name == null || name.isBlank()) ? null : byName.get(name.trim().toLowerCase());
            if (id != null) {
                any = true;
            }
            ids.add(id);
        }
        return any ? ids : null;
    }

    @Override
    public Map<String, Object> apply(OverAllState state) throws Exception {
        PlanStateAccessor accessor = new PlanStateAccessor(state);
        String goal = accessor.goal();

        // Goal follow-up injection: GoalEvaluationNode requested a re-plan
        // pass with extra guidance. The mid-pass plan state was wiped by
        // the previous node, so we run the normal planning flow but
        // append the follow-up prompt to the user goal so the planner
        // sees "do these original objectives + this next step the
        // evaluator just asked for".
        String followupPrompt = state.value(aiworkerStateKeys.GOAL_FOLLOWUP_PROMPT, "");
        if (!followupPrompt.isEmpty()) {
            log.info("[PlanGeneration] Goal follow-up active, augmenting goal with {} chars of guidance",
                    followupPrompt.length());
            goal = goal + "\n\n[Follow-up guidance]\n" + followupPrompt;
        }

        String systemPrompt = accessor.systemPrompt();
        // Persist plans under the real agent id (the same key StepExecutionNode
        // reads), NOT the per-run trace id — otherwise aiworker_plan.agent_id holds a
        // random trace string and listByAgent never matches, leaving the Plan
        // board permanently empty even after plans are generated.
        String agentId = state.value(aiworkerStateKeys.AGENT_ID, "");
        String conversationId = accessor.conversationId();

        // The graph's goal carries framework scaffolding (memory recall block,
        // scheduled-run wrapper, follow-up suffix). Persist and display the
        // scrubbed user request so the Plan board shows the actual task; the raw
        // goal still feeds the triage LLM below.
        String persistGoal = displayGoal(goal);

        log.info("[PlanGeneration] Evaluating goal: {}", persistGoal.length() > 100 ? persistGoal.substring(0, 100) + "..." : persistGoal);

        List<GraphEventPublisher.GraphEvent> events = new ArrayList<>();
        events.add(GraphEventPublisher.phase("planning", Map.of("goal", persistGoal)));

        // Delegated-plan resume gate: a plan parked on the team board resumes
        // here on ANY inbound message (settle announcement or a user asking
        // for status) — deterministic routing that never depends on how the
        // triage LLM classifies the wake-up text. Mirrors the approval-replay
        // pattern: park in the DB, resume from the DB.
        if (teamPlanBridge != null) {
            TeamPlanBridge.ParkedPlanState parked = teamPlanBridge.checkParkedPlan(conversationId);
            if (parked instanceof TeamPlanBridge.Settled settled) {
                log.info("[PlanGeneration] Delegated plan {} settled ({} results) — routing to summary",
                        settled.planId(), settled.completedResults().size());
                return PlanStateAccessor.output()
                        .needsPlanning(true)
                        .planId(settled.planId())
                        .planSteps(settled.steps())
                        .planValid(true)
                        .currentStepIndex(settled.steps().size())
                        // Summarize against the original plan goal, not the
                        // wake-up message that happened to trigger the resume.
                        .goal(settled.goal())
                        .put(PlanStateKeys.COMPLETED_RESULTS, settled.completedResults())
                        .currentPhase("plan_delegated_settled")
                        .events(events)
                        .build();
            }
            if (parked instanceof TeamPlanBridge.InFlight inFlight) {
                log.info("[PlanGeneration] Delegated plan still in flight — answering with progress");
                if (streamingHelper != null) {
                    streamingHelper.broadcastContent(conversationId, inFlight.progressText());
                }
                return PlanStateAccessor.output()
                        .needsPlanning(false)
                        .directAnswer(inFlight.progressText())
                        .currentPhase("direct_answer")
                        .contentStreamed(true)
                        .events(events)
                        .build();
            }
        }

        // Replay path: plan is already in state (injected by chatWithReplayStream); skip LLM.
        Long existingPlanId = state.<Long>value(PlanStateKeys.PLAN_ID).orElse(null);
        if (existingPlanId != null) {
            List<String> existingSteps = accessor.planSteps();
            int resumeIndex = accessor.currentStepIndex();
            log.info("[PlanGeneration] Replay mode — reusing plan {} at step {}/{}", existingPlanId, resumeIndex, existingSteps.size());
            return PlanStateAccessor.output()
                    .needsPlanning(true)
                    .planId(existingPlanId)
                    .planSteps(existingSteps)
                    .planValid(true)
                    .currentStepIndex(resumeIndex)
                    .currentPhase("plan_generated")
                    .events(events)
                    .build();
        }

        try {
            // PLANNING_PROMPT is the sole system message; we deliberately do NOT
            // concatenate the agent's full systemPrompt (wiki / skill / memory guidance),
            // which would dilute the triage instructions.
            List<Message> promptMessages = new ArrayList<>();
            promptMessages.add(new SystemMessage(PLANNING_PROMPT));
            String workspaceBasePath = state.value(aiworkerStateKeys.WORKSPACE_BASE_PATH, "");
            com.aiworker.agent.context.ChatOrigin chatOrigin =
                    state.<com.aiworker.agent.context.ChatOrigin>value(aiworkerStateKeys.CHAT_ORIGIN)
                            .orElse(com.aiworker.agent.context.ChatOrigin.EMPTY);
            String runtimeModelName = state.value(aiworkerStateKeys.RUNTIME_MODEL_NAME, "");
            String runtimeProviderId = state.value(aiworkerStateKeys.RUNTIME_PROVIDER_ID, "");
            promptMessages.add(new UserMessage(
                    RuntimeContextInjector.buildContextMessage(
                            workspaceBasePath, null, chatOrigin, runtimeModelName, runtimeProviderId)));

            // Advertise available tools so the LLM can recognize when an action is possible,
            // but do NOT force "any tool usage implies multi-step" — single-hop tool use
            // should resolve to a 1-step plan, not a multi-step decomposition.
            if (toolSet != null && !toolSet.callbacks().isEmpty()) {
                String toolNames = toolSet.callbacks().stream()
                        .map(cb -> cb.getToolDefinition().name())
                        .collect(Collectors.joining(", "));
                promptMessages.add(new UserMessage(tr("plan.triage.tool_hint",
                        "可用工具：" + toolNames + "\n单次工具调用应归为单步（B），不要拆成多步。",
                        toolNames)));
            }

            // Advertise delegatable agents. A team lead advertises its member
            // roster with mandatory assignment (steps hand off to the team
            // board and run in parallel there); everyone else advertises the
            // workspace-wide specialist list with optional assignment.
            AgentTeamEntity leadTeam = null;
            if (teamPlanBridge != null) {
                Long numericAgentId = parseNumericAgentId(agentId);
                leadTeam = numericAgentId == null ? null
                        : teamPlanBridge.leadTeam(numericAgentId).orElse(null);
            }
            if (leadTeam != null) {
                String memberLines = teamPlanBridge.roster(leadTeam).stream()
                        .map(a -> "- " + a.getName()
                                + (StringUtils.hasText(a.getDescription()) ? "：" + a.getDescription() : ""))
                        .collect(Collectors.joining("\n"));
                String leadFallback = "你是团队「" + leadTeam.getName() + "」的 lead。多步任务的每个步骤都将分派到团队任务板，"
                        + "由成员并行执行。团队成员：\n" + memberLines
                        + "\n要求：\n"
                        + "1. 在 step_agents 数组为每个步骤填写一名成员名称（与 steps 同序、等长，不允许留空）。\n"
                        + "2. 在 step_deps 数组标注每个步骤的前置步骤序号（1 起始，逗号分隔；无前置填空字符串）。"
                        + "相互独立的步骤请不要标注前置，以便并行执行。\n"
                        + "3. 每个步骤描述必须自包含——执行成员看不到本对话，把所需的输入与要求写进步骤里。";
                promptMessages.add(new UserMessage(tr("plan.triage.lead_team_intro",
                        leadFallback, leadTeam.getName(), memberLines)));
            } else {
                List<AgentEntity> delegatable = listDelegatableAgents(chatOrigin.workspaceId(), agentId);
                if (!delegatable.isEmpty()) {
                    String agentLines = delegatable.stream()
                            .map(a -> "- " + a.getName()
                                    + (StringUtils.hasText(a.getDescription()) ? "：" + a.getDescription() : ""))
                            .collect(Collectors.joining("\n"));
                    String specialistFallback = "可委派的专职 Agent（仅当某步骤明显属于其专长时才指派，否则该步骤留空、由你自己执行）：\n"
                            + agentLines
                            + "\n若要委派，在 step_agents 数组对应位置填写 Agent 名称（与 steps 同序、等长）；"
                            + "不委派的步骤填空字符串。多数步骤通常不需要委派。";
                    promptMessages.add(new UserMessage(tr("plan.triage.specialist_intro",
                            specialistFallback, agentLines)));
                }
            }

            // Inject working context (rolling conversation summary) so triage respects
            // prior constraints without re-reading full history.
            String workingContext = accessor.workingContext();
            if (!workingContext.isEmpty()) {
                promptMessages.add(new UserMessage(tr("plan.triage.working_context",
                        "以下是此前对话中用户提出的约束、说明和上下文，请在分流时参考：\n\n" + workingContext,
                        workingContext)));
            }

            promptMessages.add(new UserMessage(tr("plan.triage.goal_prefix",
                    "用户目标：" + goal, goal)));

            // Append JSON schema hint generated by BeanOutputConverter so the LLM
            // knows the exact expected structure (replaces hand-written schema in PLANNING_PROMPT).
            BeanOutputConverter<TriageResult> converter = new BeanOutputConverter<>(TriageResult.class);
            promptMessages.add(new UserMessage(converter.getFormat()));

            Prompt prompt = new Prompt(promptMessages);

            // Broadcast a lightweight progress token so the frontend shows activity
            // during the silent triage call (typically 1-3 s).
            if (streamingHelper != null) {
                streamingHelper.broadcastProgress(conversationId, tr("plan.triage.progress", "分析中..."));
            }

            // Silent streaming call — structured JSON is parsed below; tokens are not forwarded to the client.
            long triageStartMs = System.currentTimeMillis();
            NodeStreamingChatHelper.StreamResult result = streamingHelper.streamCallSilent(
                    chatModel, prompt, conversationId, "plan_generation");

            // Prompt-too-long handling: compact the conversation window and retry once.
            if (result.isPromptTooLong() && conversationWindowManager != null) {
                log.warn("[PlanGeneration] Prompt too long, attempting compaction and retry");
                List<Message> compactedMessages = conversationWindowManager.compactForRetry(
                        promptMessages.subList(1, promptMessages.size()));
                if (compactedMessages != null) {
                    List<Message> retryMessages = new ArrayList<>();
                    retryMessages.add(promptMessages.get(0));
                    retryMessages.addAll(compactedMessages);
                    result = streamingHelper.streamCallSilent(
                            chatModel, new Prompt(retryMessages), conversationId, "plan_generation_compact_retry");
                }
            }

            long triageMs = System.currentTimeMillis() - triageStartMs;

            String llmResponse = result.text();
            log.info("[PlanGeneration] Triage completed in {}ms", triageMs);
            log.debug("[PlanGeneration] LLM response: {}", llmResponse);

            // D-6: emit triage perf summary
            events.add(GraphEventPublisher.perfSummary("triage", Map.of(
                    "triage_ms", triageMs,
                    "prompt_tokens", result.promptTokens(),
                    "completion_tokens", result.completionTokens()
            )));

            // Fast-fail when the triage call failed (provider timeout / cooldown).
            // The result may still carry a placeholder text such as
            // "[错误] LLM 调用失败，已达最大重试次数". Previously this fell
            // through to the catch block, created a single-step plan, and then
            // waited through a second full retry cycle in step_execution — the
            // UI sat on "正在准备回复" for minutes. Report the failure once.
            boolean triageFailed = (result.errorMessage() != null && !result.errorMessage().isBlank())
                    // Error results may still carry a placeholder text like
                    // "[错误] LLM 调用失败，已达最大重试次数", which is non-blank.
                    || llmResponse.startsWith("[错误]");
            if (triageFailed) {
                log.error("[PlanGeneration] Triage LLM failed: {}", result.errorMessage());
                String failedMessage = "模型服务暂时不可用，请稍后重试。";
                streamingHelper.broadcastContent(conversationId, failedMessage);
                return PlanStateAccessor.output()
                        .needsPlanning(false)
                        .directAnswer(failedMessage)
                        .currentPhase("direct_answer")
                        .contentStreamed(true)
                        .mergeUsage(state, result)
                        .events(events)
                        .build();
            }

            TriageResult triage;
            if (!StringUtils.hasText(llmResponse)) {
                // An upstream model can occasionally finish without content.
                // Treat it as a recoverable single-step route, not a parser
                // exception (and therefore not a false backend ERROR).
                log.warn("[PlanGeneration] Triage returned empty content; using single-step fallback");
                triage = new TriageResult(true, null, "single_step",
                        List.of(persistGoal), null, null);
            } else {
                triage = converter.convert(llmResponse);
            }
            boolean needsPlanning = triage != null && triage.needsPlanning();

            if (!needsPlanning) {
                // Category (A): direct answer — push to client and terminate via DirectAnswerNode.
                String directAnswer = triage != null && triage.directAnswer() != null
                        ? triage.directAnswer() : llmResponse;

                // Evidence gate: catch a mis-routed A that actually needs tools.
                // Downgrading to a single-step plan keeps tool access; the cost of
                // a false positive is one extra executor pass, while a missed
                // misroute drops the whole task silently.
                if (guardrailMatcher.shouldOverrideDirectAnswer(goal, directAnswer)) {
                    log.warn("[PlanGeneration] Evidence gate overrode direct-answer route; "
                            + "downgrading to single-step plan so tools can execute (goal: {})",
                            goal.length() > 60 ? goal.substring(0, 60) + "..." : goal);
                    List<String> gatedSteps = List.of(persistGoal);
                    var gatedPlan = planningService.createPlan(agentId, conversationId, persistGoal, gatedSteps);
                    events.add(GraphEventPublisher.planCreated(gatedPlan.getId(), gatedSteps));
                    return PlanStateAccessor.output()
                            .needsPlanning(true)
                            .planId(gatedPlan.getId())
                            .planSteps(gatedSteps)
                            .planValid(true)
                            .currentStepIndex(0)
                            .currentPhase("plan_generated")
                            .planThinking(result.thinking())
                        .thinkingStreamed(!result.thinking().isEmpty())
                            .mergeUsage(state, result)
                            .events(events)
                            .build();
                }

                log.info("[PlanGeneration] Direct-answer route taken (no tools, no planning)");

                // The triage prompt is a router persona ("你是任务分流器"), so for
                // self-identity questions its direct_answer describes itself as a
                // task router instead of the configured employee. Re-answer only
                // that narrow class with the agent's own system prompt; ordinary
                // knowledge Q&A keeps the original single-call fast path so we
                // don't add a second LLM round-trip to every direct answer.
                boolean identityQuestion = guardrailMatcher.isSelfIdentityQuestion(goal);
                NodeStreamingChatHelper.StreamResult personaResult = null;
                if (identityQuestion && StringUtils.hasText(systemPrompt)) {
                    personaResult = answerAsAgent(state, systemPrompt, goal, workingContext);
                    if (personaResult != null && StringUtils.hasText(personaResult.text())) {
                        directAnswer = personaResult.text();
                    } else {
                        streamingHelper.broadcastContent(conversationId, directAnswer);
                    }
                } else {
                    streamingHelper.broadcastContent(conversationId, directAnswer);
                }

                String answerThinking = personaResult != null && StringUtils.hasText(personaResult.thinking())
                        ? personaResult.thinking()
                        : result.thinking();

                PlanStateAccessor.OutputBuilder directOut = PlanStateAccessor.output()
                        .needsPlanning(false)
                        .directAnswer(directAnswer)
                        .currentPhase("direct_answer")
                        .contentStreamed(true)
                        .planThinking(answerThinking)
                        .thinkingStreamed(!answerThinking.isEmpty())
                        .events(events);
                if (personaResult != null) {
                    directOut.mergeUsage(state, result, personaResult);
                } else {
                    directOut.mergeUsage(state, result);
                }
                return directOut.build();
            }

            // Categories (B) single-step or (C) multi-step: extract steps.
            List<String> steps = triage != null ? triage.steps() : null;
            if (steps == null || steps.isEmpty()) {
                // LLM asked for planning but produced no steps — fall back to a
                // synthetic 1-step plan using the user's goal so the executor
                // can still reach the tools. (Previous behavior dropped back to
                // direct_answer, which silently stripped tool capability.)
                log.warn("[PlanGeneration] needs_planning=true with empty steps; falling back to single-step plan");
                steps = List.of(persistGoal);
            }

            // Team hand-off: a lead whose every step resolved to a member
            // parks the plan on the task board and ends the turn — execution
            // continues through the board's dispatch/announce machinery, and
            // any later message resumes via the delegated-plan gate above.
            if (leadTeam != null) {
                List<Long> memberIds = teamPlanBridge.resolveMembers(leadTeam, steps,
                        triage != null ? triage.stepAgents() : null);
                if (memberIds != null) {
                    List<List<Integer>> stepDeps = parseStepDeps(
                            triage != null ? triage.stepDeps() : null, steps.size());
                    var delegatedPlan = planningService.createPlan(
                            agentId, conversationId, persistGoal, steps, memberIds);
                    events.add(GraphEventPublisher.planCreated(delegatedPlan.getId(), steps));
                    String announcement = teamPlanBridge.delegatePlan(leadTeam,
                            delegatedPlan.getId(), persistGoal, steps, stepDeps,
                            memberIds, conversationId);
                    streamingHelper.broadcastContent(conversationId, announcement);
                    log.info("[PlanGeneration] Plan {} handed off to team {} board ({} steps)",
                            delegatedPlan.getId(), leadTeam.getId(), steps.size());
                    return PlanStateAccessor.output()
                            .needsPlanning(false)
                            .directAnswer(announcement)
                            .currentPhase("direct_answer")
                            .contentStreamed(true)
                            .planThinking(result.thinking())
                        .thinkingStreamed(!result.thinking().isEmpty())
                            .mergeUsage(state, result)
                            .events(events)
                            .build();
                }
                log.info("[PlanGeneration] Lead plan not fully assigned to members; "
                        + "falling back to the serial pipeline");
            }

            // Resolve any per-step agent delegation the planner asked for. Null
            // when nothing is delegated, keeping createPlan on the legacy path.
            List<Long> stepAgentIds = resolveStepAgents(steps,
                    triage != null ? triage.stepAgents() : null,
                    chatOrigin.workspaceId(), agentId);
            var plan = planningService.createPlan(agentId, conversationId, persistGoal, steps, stepAgentIds);
            log.info("[PlanGeneration] Plan created: id={}, steps={} ({}){}",
                    plan.getId(), steps.size(), steps.size() == 1 ? "single-step" : "multi-step",
                    stepAgentIds != null ? ", per-step delegation=" + stepAgentIds : "");

            events.add(GraphEventPublisher.planCreated(plan.getId(), steps));

            // Auto-derive a goal from a genuine multi-step plan so the
            // Plan-Execute path engages the goal subsystem. Injected into
            // ACTIVE_GOAL so this same run's GoalEvaluationNode evaluates it.
            GoalEntity autoGoal = maybeAutoCreateGoal(accessor, steps);
            if (autoGoal != null && goalService != null) {
                // Surface it to the UI exactly like the setGoal tool does
                // ({goalId, conversationId, goal}) so the goal panel hydrates
                // even though the user never called setGoal. Same SSE event the
                // frontend goal store already listens for.
                events.add(new GraphEventPublisher.GraphEvent("goal_created", Map.of(
                        "goalId", String.valueOf(autoGoal.getId()),
                        "conversationId", conversationId,
                        "goal", goalService.toResponse(autoGoal)), System.currentTimeMillis()));
            }

            PlanStateAccessor.OutputBuilder planOut = PlanStateAccessor.output()
                    .needsPlanning(true)
                    .planId(plan.getId())
                    .planSteps(steps)
                    .planValid(true)
                    .currentStepIndex(0)
                    .currentPhase("plan_generated")
                    .contentStreamed(true)
                    .planThinking(result.thinking())
                        .thinkingStreamed(!result.thinking().isEmpty())
                    .mergeUsage(state, result)
                    .events(events);
            if (autoGoal != null) {
                planOut.put(aiworkerStateKeys.ACTIVE_GOAL, autoGoal);
            }
            return planOut.build();

        } catch (Exception e) {
            log.error("[PlanGeneration] Triage failed, falling back to single-step plan: {}", e.getMessage(), e);
            // When the triage LLM fails or returns unparseable output we now fall back to
            // a single-step plan (the user's goal verbatim) instead of a direct text
            // answer. This preserves tool access on the failure path; the previous
            // "direct answer" fallback silently degraded tool-requiring tasks.
            try {
                var plan = planningService.createPlan(agentId, conversationId, persistGoal, List.of(persistGoal));
                events.add(GraphEventPublisher.planCreated(plan.getId(), List.of(persistGoal)));
                return PlanStateAccessor.output()
                        .needsPlanning(true)
                        .planId(plan.getId())
                        .planSteps(List.of(persistGoal))
                        .planValid(true)
                        .currentStepIndex(0)
                        .currentPhase("plan_generated")
                        .events(events)
                        .build();
            } catch (Exception persistErr) {
                log.error("[PlanGeneration] Single-step fallback persistence also failed: {}", persistErr.getMessage());
                return PlanStateAccessor.output()
                        .needsPlanning(false)
                        .directAnswer("抱歉，我暂时无法完成任务分流，请重试或换一种方式描述任务。")
                        .currentPhase("direct_answer")
                        .events(events)
                        .build();
            }
        }
    }

    /**
     * Answers a triage {@code direct_answer} turn in the configured employee's
     * voice.
     * <p>
     * The triage prompt is a routing persona, so its {@code direct_answer} talks
     * like a task router rather than the employee the user picked ("我是一个任务
     * 分流器"). This second pass uses the agent's real system prompt (role /
     * goal / backstory / instructions) plus its tools and working context, and
     * streams the result live so the user sees the configured persona answer.
     *
     * @return the streaming result, or {@code null} when the call is
     *         unavailable / fails (caller falls back to the triage text)
     */
    private NodeStreamingChatHelper.StreamResult answerAsAgent(
            OverAllState state, String systemPrompt, String goal, String workingContext) {
        if (streamingHelper == null || chatModel == null) {
            return null;
        }
        try {
            List<Message> answerMessages = new ArrayList<>();
            // Persona + answer constraints live in the system message so the
            // real user message stays last (models weigh the trailing turn most).
            answerMessages.add(new SystemMessage(systemPrompt
                    + "\n\n[回答要求] 直接以你被配置的身份回答用户。不要提及\"任务分流器\""
                    + "\"路由\"\"规划器\"等系统内部角色，不要输出 JSON。"
                    + "回答应简洁，并贴合你的职责与已知上下文。"));

            String workspaceBasePath = state.value(aiworkerStateKeys.WORKSPACE_BASE_PATH, "");
            ChatOrigin chatOrigin = state.<ChatOrigin>value(aiworkerStateKeys.CHAT_ORIGIN)
                    .orElse(ChatOrigin.EMPTY);
            String runtimeModelName = state.value(aiworkerStateKeys.RUNTIME_MODEL_NAME, "");
            String runtimeProviderId = state.value(aiworkerStateKeys.RUNTIME_PROVIDER_ID, "");
            answerMessages.add(new UserMessage(RuntimeContextInjector.buildContextMessage(
                    workspaceBasePath, null, chatOrigin, runtimeModelName, runtimeProviderId)));

            if (toolSet != null && !toolSet.callbacks().isEmpty()) {
                String toolNames = toolSet.callbacks().stream()
                        .map(cb -> cb.getToolDefinition().name())
                        .collect(Collectors.joining(", "));
                answerMessages.add(new UserMessage(
                        "你当前可用的工具：" + toolNames
                                + "\n当用户询问你能做什么时，结合你的角色与这些能力如实回答。"));
            }

            if (StringUtils.hasText(workingContext)) {
                answerMessages.add(new UserMessage(
                        "以下是此前对话中用户提出的约束、说明和上下文，请据此回答：\n\n"
                                + workingContext));
            }

            answerMessages.add(new UserMessage("用户消息：" + goal));

            String conversationId = state.<String>value(aiworkerStateKeys.CONVERSATION_ID, "");
            return streamingHelper.streamCall(chatModel, new Prompt(answerMessages),
                    conversationId, "direct_answer");
        } catch (Exception e) {
            log.warn("[PlanGeneration] Persona answer failed, falling back to triage text: {}",
                    e.toString());
            return null;
        }
    }

}
