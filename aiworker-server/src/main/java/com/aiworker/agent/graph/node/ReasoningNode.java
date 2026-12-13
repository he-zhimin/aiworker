package com.aiworker.agent.graph.node;

import com.alibaba.cloud.ai.graph.OverAllState;
import com.alibaba.cloud.ai.graph.action.NodeAction;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.util.StringUtils;
import com.aiworker.agent.AgentToolSet;
import com.aiworker.agent.GraphEventPublisher;
import com.aiworker.llm.chatmodel.ThinkingLevelHolder;
import com.aiworker.agent.graph.NodeStreamingChatHelper;
import com.aiworker.agent.context.ConversationWindowManager;
import com.aiworker.agent.context.LoopBudgetConfig;
import com.aiworker.agent.context.PrefixBudgetPlan;
import com.aiworker.agent.context.LoopMessageBudgeter;
import com.aiworker.agent.context.RuntimeContextInjector;
import com.aiworker.agent.context.TokenEstimator;
import com.aiworker.agent.graph.state.FinishReason;
import com.aiworker.agent.graph.state.aiworkerStateAccessor;
import com.aiworker.agent.graph.state.aiworkerStateKeys;
import com.aiworker.agent.graph.state.SourceEvidenceLedger;

import com.aiworker.channel.web.ChatStreamTracker;
import com.aiworker.team.service.TeamContextBuilder;

import java.util.*;
import java.util.regex.Pattern;
import java.util.concurrent.CancellationException;

import static com.aiworker.agent.graph.state.aiworkerStateKeys.*;

/**
 * 推理节点（ReAct Thought 阶段）
 * <p>
 * 调用 LLM 进行单次推理，判断是否需要工具调用。
 * 关键：通过 internalToolExecutionEnabled=false 禁用 ChatModel 内部工具循环，
 * 使 StateGraph 完全控制 ReAct 循环。
 * <p>
 * 支持 forced_tool_call 机制：当审批通过后的重放请求到达时，
 * 跳过 LLM 调用，直接发出预批准的工具调用。
 * <p>
 * 使用 {@link NodeStreamingChatHelper} 进行流式调用，实时推送 content/thinking 增量。
 *
 * @author aiworker Team
 */
@Slf4j
public class ReasoningNode implements NodeAction {

    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

    private static aiworkerStateAccessor.OutputBuilder reasonOutput() {
        return aiworkerStateAccessor.output();
    }

    /**
     * 单次 LLM 调用的默认最大输出 token 数，防止退化输出无限生成。
     * <p>
     * RFC-049 follow-up (2026-04-27): bumped 4096 → 16384. 4096 was hitting
     * the cap when models emit large generative tool_call args (e.g. renderDocx
     * with a multi-thousand-character markdown body) on top of thinking
     * content for reasoning_effort=high — the JSON args got truncated mid-
     * stream, the tool failed to parse, the docx was never generated. 16k is
     * the conservative ceiling that covers typical "write a long document"
     * tool calls without enabling true runaway loops (those are bounded by
     * iteration count, not per-call tokens).
     */
    private static final int DEFAULT_MAX_OUTPUT_TOKENS = 16384;

    /**
     * Stateless singleton used to budget the per-iteration working message
     * list. Static-final because the budgeter holds no mutable state — the
     * choice keeps the existing ReasoningNode constructor surface unchanged
     * (it already carries 13 parameters across 5 overloads) and makes the
     * dependency obvious to anyone reading the class.
     */
    private static final LoopMessageBudgeter LOOP_BUDGETER = new LoopMessageBudgeter();

    /**
     * Fallback context window used when no provider-level value is wired in.
     * Calibrated to the same default {@code ConversationWindowProperties}
     * uses for its multi-turn budget so the two layers stay in sync. Models
     * with smaller windows still benefit — the budgeter triggers earlier on
     * raw message volume via {@code absoluteMaxMessages}.
     */
    private static final int DEFAULT_LOOP_CONTEXT_WINDOW_TOKENS = 128_000;

    /**
     * Conservative buffer added to the per-loop budget's reservedPrefixTokens
     * to cover non-history prompt segments that are appended <em>after</em>
     * the budget runs: the runtime-rendered skill catalog, runtime-context
     * snapshot, wiki injection, progress ledger snapshot, and assorted
     * marker SystemMessages. Underestimating here only delays the trigger
     * slightly; loop invariants (anchor preservation, tool-pair integrity)
     * are unaffected. Sized for a typical agent with 20–30 skills and
     * moderate wiki content.
     */
    private static final int LOOP_PREFIX_AUXILIARY_RESERVE_TOKENS = 4_000;

    /**
     * DashScope's native chat API caps {@code max_tokens} at 8192 and returns a
     * 400 {@code InvalidParameter} ("Range of max_tokens should be [1, 8192]")
     * for anything larger. The failover layer misclassifies that 400 as
     * "model not found" and silently switches to a different provider, so the
     * per-call ceiling must be clamped to this value for DashScope-backed
     * models — keeping {@link #DEFAULT_MAX_OUTPUT_TOKENS} for every other
     * provider that does accept the larger budget.
     */
    private static final int DASHSCOPE_MAX_OUTPUT_TOKENS = 8192;

    /**
     * Hard ceiling for a single max_tokens-continuation boost. Two doublings of
     * the 16k default lands here; beyond this the budget is wrong, not the
     * turn, so the run degrades to INCOMPLETE instead of extending endlessly.
     */
    private static final int MAX_OUTPUT_CONTINUATION_HARD_CAP = 32_768;

    /**
     * Share of the context window that accumulated tool results may occupy
     * before P1-3 folds the oldest bodies into placeholders. Tool output is the
     * largest and most volatile context segment; 35% leaves room for the system
     * prompt, the conversation history and the next model response.
     */
    private static final double TOOL_RESULT_BUDGET_RATIO = 0.35;

    /** Conservative chars-per-token estimate for CJK-heavy tool output. */
    private static final double APPROX_CHARS_PER_TOKEN = 3.0;

    /**
     * Max times to re-prompt the model when it returns a completely empty turn
     * (no tool call, no content, no thinking) before accepting termination.
     * A blank turn is otherwise treated as a final answer and ends the run; on
     * long multi-step tasks that surfaces as the agent quitting mid-way.
     */
    private static final int MAX_EMPTY_COMPLETION_RETRIES = 2;

    /**
     * Number of newest tool-response messages kept verbatim in the model
     * input; older ones have their bodies collapsed to a one-line "old
     * output cleared" placeholder while keeping the toolCallId / tool name
     * so the assistant/tool pairing remains valid. The latest few results
     * are what the model is reasoning over right now — beyond that, the
     * content is history and re-call (or read_file on the spill path) is
     * cheaper than carrying every previous body forward across iterations.
     */
    private static final int KEEP_RECENT_TOOL_RESPONSES = 3;

    /** Continuation nudge appended to the prompt when the model returns an empty turn. */
    private static final String EMPTY_COMPLETION_NUDGE =
            "Your previous turn was empty. If the task is not yet complete, continue now "
            + "with the next concrete step — call a tool or write the next part. If every "
            + "required step is already done, output the final answer to the user now.";

    /**
     * Continuation nudge for the most common premature-stop pattern: an empty
     * turn immediately after a successful tool call. The tool result is already
     * in context but the model stopped before writing the user-facing answer
     * (e.g. a download URL produced by a send-file tool). Anchoring the nudge to
     * the tool result recovers the answer in the same run instead of leaving the
     * user to send another message to resume.
     */
    private static final String POST_TOOL_EMPTY_NUDGE =
            "上一步工具已成功返回(结果在上文)。请基于工具结果直接给出面向用户的最终答复"
            + "(例如下载地址 / 执行结论),不要停在思考阶段,也不要只描述\"接下来要做什么\"。";

    /**
     * Continuation nudge for a turn that carries reasoning/thinking but no
     * visible content and no tool call. Interleaved-thinking models sometimes
     * "decide" the task is done in their reasoning yet never emit the answer
     * text; this re-prompts them to write it (or call the next tool).
     */
    private static final String THINKING_ONLY_NUDGE =
            "你已完成思考但还没有输出正文。请现在把面向用户的最终答案写出来;"
            + "如果还有未完成的步骤,则立即调用对应工具。";

    /**
     * Continuation nudge when the model hit {@code max_tokens} mid-answer
     * (provider reports finish_reason=length). The assistant's already-streamed
     * text is prepended as context and this message asks the model to pick up
     * exactly where it left off instead of restarting.
     */
    private static final String MAX_OUTPUT_CONTINUATION_NUDGE =
            "你的答复因为输出长度限制(max_tokens)被截断了。上文是你已经输出的完整内容,"
            + "请严格从中断处继续输出剩余部分,不要重复已经写过的内容,也不要用\"(接上)\"之类的占位。";

    /**
     * Per-answer cap on max-token continuation re-prompts. A second consecutive
     * length-truncation means the budget itself is wrong, not just this turn;
     * stopping keeps the run from burning tokens in an endless extend loop.
     */
    private static final int MAX_OUTPUT_CONTINUATION_RETRIES = 2;

    /**
     * Continuation nudge for the "narration-only" stop: the model describes the
     * next action ("开始分片写 HTML，第一片包含……：") but emits no tool_call, so the
     * run ends with a promise and no artifact. Unlike an empty turn there IS
     * visible text, so without this branch the final-answer path accepts the
     * promise as the answer.
     */
    private static final String NARRATION_NUDGE =
            "你上一条回复只描述了\"接下来要做什么\"，但没有发出任何 tool_call，任务实际上没有推进。"
            + "现在立刻调用对应工具开始执行：写文件就调用 write_file（每次写 1–2 页，不要试图一次写完），"
            + "然后按流程继续 render_html_deck → build_html_deck.py → send_file。"
            + "不要在聊天里回显 HTML，也不要再用\"开始 / 接下来 / 现在\"加动作描述结束回复。";

    /**
     * Why a no-tool-call reasoning turn cannot yet be accepted as a final answer.
     * Both non-FINAL states route a turn into the bounded continuation-nudge loop
     * instead of letting the final-answer branch emit an empty string and end the
     * run prematurely.
     */
    enum ContinuationIntent {
        /**
         * Real user-facing content present, or a tool call, or a failure owned by
         * another branch (fatal / prompt-too-long / partial) — finalize normally.
         */
        FINAL,
        /**
         * Reasoning/thinking present but no visible content and no tool call. The
         * model "thought it was done" without writing the answer — common on
         * interleaved-thinking models after a tool result. Nudge it to emit it.
         */
        THINKING_ONLY,
        /**
         * Visible text present but it is only a promise/narration of the next
         * action ("开始写…："、'接下来我会生成…'), with no tool call. Accepting it as
         * the final answer ends the run with no artifact, so nudge for the actual
         * tool call instead.
         */
        NARRATION,
        /** No content, no thinking, no tool call — a fully blank turn. Nudge to continue. */
        BLANK,
    }

    /**
     * Classify a no-tool-call turn's continuation intent. Fatal / prompt-too-long
     * / partial results are handled by their own branches and must not be misread
     * as needing a nudge.
     */
    static ContinuationIntent classifyContinuation(NodeStreamingChatHelper.StreamResult result) {
        if (result == null || result.hasToolCalls() || result.hasFatalError()
                || result.isPromptTooLong() || result.partial()) {
            return ContinuationIntent.FINAL;
        }
        boolean noContent = result.text() == null || result.text().isBlank();
        if (!noContent) {
            return looksLikeNarration(result.text())
                    ? ContinuationIntent.NARRATION
                    : ContinuationIntent.FINAL;
        }
        boolean noThinking = result.thinking() == null || result.thinking().isBlank();
        return noThinking ? ContinuationIntent.BLANK : ContinuationIntent.THINKING_ONLY;
    }

    /** 结尾是冒号/省略号，或开头是"接下来/现在/我将"这类预告语。 */
    private static final Pattern NARRATION_TAIL = Pattern.compile("[：:…]$|\\.\\.\\.$");
    private static final Pattern NARRATION_LEAD = Pattern.compile(
            "^(接下来|下面|现在|马上|随后|我将|我会|我先|我这就|正在|开始|首先|好的?[，,]?我(这|马上)?(就|会|将))");
    /**
     * 出现在句中（不一定在开头）的"下一步"预告词。线上原样：
     * "合同与示例已读入。接下来按「封面 → … → 结语」共 8 页规划，底色交替，
     * 分片写入 HTML。" —— 读契约/示例这种前置步骤会把预告词从句首挤到第二句，
     * 只认句首的 {@link #NARRATION_LEAD} 会漏判，回合停在"我先规划好了"，
     * 用户看到的就是"输出到一半就没有了"。
     */
    private static final Pattern NARRATION_PLAN_MARKER = Pattern.compile(
            "接下来|下面(我|将|会|要)|随后|紧接着|马上|我这就|现在开始|准备(开始)?(写|生成|制作|输出)");
    /** 文案里必须出现动作动词，纯感慨不算预告。 */
    private static final Pattern NARRATION_ACTION = Pattern.compile(
            "写|生成|创建|调用|读取|保存|发送|构建|输出|执行|渲染|撰写|整理|write|create|call|build|render|generate",
            Pattern.CASE_INSENSITIVE);
    /**
     * 未执行的修正计划："统一把标题改为…，重写全文。" 这类没有冒号/预告词的叙述。
     * 除"重写/改为/修复"外还覆盖渲染报错后模型常用的几何修正动词
     * （拉高/上移/压缩/重新渲染/overwrite 全文）——只写"仍需拉高至 ≥428px，
     * 直接 overwrite 全文并重新渲染"而不调用工具，同样说明任务没有推进。
     */
    private static final Pattern NARRATION_EDIT_ACTION = Pattern.compile(
            "重写|重排|重新生[成写]|重新构建|重新渲染|重新跑|overwrite|改为|改成|调整为|补齐|补全|修复"
                    + "|拉高|加高|加宽|上移|下移|左移|右移|前移|后移|压缩|缩小|放大|缩减|替换|覆盖",
            Pattern.CASE_INSENSITIVE);
    /** 仅在提到交付物时才把修正动词当作未执行预告，避免误伤普通答复。 */
    private static final Pattern NARRATION_ARTIFACT = Pattern.compile(
            "页|页面|HTML|PPT|幻灯片|元素|布局|版式|字号|间距|文本框|封面|页脚|标题|文件",
            Pattern.CASE_INSENSITIVE);
    /** 用户请求明显包含 PPT 生成，但文本里没有任何交付证据，视为未执行的预告。 */
    private static final Pattern PPT_INTENT = Pattern.compile(
            "PPT|pptx|演示文稿|幻灯片", Pattern.CASE_INSENSITIVE);

    /** 已交付证据：只保留真实可点击的下载链接。单纯的中文完成声明（“已生成”“已完成”）
     * 以及工具名/文件名的文本提及（send_file、report.pptx）都不可作豁免，因为模型可能
     * 在计划文字里顺口提到，而并未实际调用工具或生成文件，误判为已交付会导致
     * “只说不干、无 PPT 就结束”。 */
    private static final Pattern NARRATION_DELIVERED = Pattern.compile("https?://");

    /**
     * 判断一条"有文字但没有 tool_call"的回复是不是纯预告：模型说"开始写…："
     * 却没有任何工具调用时，任务实际上没有推进，不能当作最终答案接受。
     * 不再按长度硬截断，避免长 PPT 生成计划漏过检测。
     */
    static boolean looksLikeNarration(String text) {
        if (text == null) {
            return false;
        }
        String trimmed = text.trim();
        if (trimmed.isEmpty()) {
            return false;
        }
        if (NARRATION_DELIVERED.matcher(trimmed).find()) {
            return false;
        }
        boolean promise = NARRATION_TAIL.matcher(trimmed).find()
                || NARRATION_LEAD.matcher(trimmed).find()
                || NARRATION_PLAN_MARKER.matcher(trimmed).find();
        if (promise && NARRATION_ACTION.matcher(trimmed).find()) {
            return true;
        }
        // 没有冒号/预告词，但整段只是在描述"接下来要改什么"的修正计划
        // （例如"统一把页面标题改为…，并相应调整各页元素位置，重写全文。"），
        // 同样属于未执行的预告。
        boolean editPlan = NARRATION_EDIT_ACTION.matcher(trimmed).find()
                && NARRATION_ARTIFACT.matcher(trimmed).find();
        if (editPlan) {
            return true;
        }
        // 明确提到 PPT 交付但未给出任何交付证据（链接 / send_file / .pptx 文件名），
        // 视为未执行的预告，防止模型只说不干就结束回合。
        return PPT_INTENT.matcher(trimmed).find()
                && !NARRATION_DELIVERED.matcher(trimmed).find();
    }

    /**
     * A fully blank turn (no tool call, no content, no thinking) is not a usable
     * answer — it would route to the final-answer branch as an empty string and
     * terminate the run. Retained as a thin predicate over {@link #classifyContinuation}.
     */
    static boolean isEmptyCompletion(NodeStreamingChatHelper.StreamResult result) {
        return classifyContinuation(result) == ContinuationIntent.BLANK;
    }

    /**
     * True when the newest conversational turn in the model input is a tool
     * response — i.e. the model is about to reason over a fresh tool result. Used
     * to pick the result-anchored continuation nudge for the common "empty turn
     * right after a tool call" stop pattern.
     */
    static boolean lastTurnIsToolResponse(List<Message> messages) {
        if (messages == null) {
            return false;
        }
        for (int i = messages.size() - 1; i >= 0; i--) {
            Message m = messages.get(i);
            if (m instanceof ToolResponseMessage) {
                return true;
            }
            if (m instanceof UserMessage || m instanceof AssistantMessage) {
                return false;
            }
        }
        return false;
    }

    /**
     * Tool-use enforcement clause appended to every ReasoningNode
     * system prompt. Treats narration ("I will now …") as a protocol violation
     * to prevent the recurring failure mode where a model says it will call a
     * tool but emits the description as final_answer text instead.
     */
    private static final String TOOL_USE_ENFORCEMENT = "\n\n"
            + "## 工具调用纪律（必读）\n\n"
            + "- 你**必须**直接调用工具来产生结果，不允许只用文字描述\"接下来要做什么\"。\n"
            + "- 当你说要执行某个动作（如生成文件、发送消息、调用接口、生成 docx），\n"
            + "  你**必须**在同一条回复里**立即发出对应的 tool_call**，不允许只写文字承诺。\n"
            + "- 禁止以\"现在 / 接下来 / 我将 / 直接生成 / 我直接\"+动作描述结束本轮回复——\n"
            + "  这种叙述会让系统误判任务已完成，**实际上工具没被调用**，结果文件不会产生。\n"
            + "- 如果上一次工具调用因 args JSON 截断（max_tokens 超限）失败，\n"
            + "  请重新调用同一工具但**缩小内容**，或拆成多次顺序调用，**不要改成纯文字回答**。\n"
            + "- 只在确实没有合适工具，或所有工具步骤都已完成、可以最终回答用户时，\n"
            + "  才输出无 tool_call 的纯文字回答。\n\n"
            + "## 进度跟踪（多步任务强制规则，不可绕过）\n\n"
            + "**触发条件**：用户的任务包含 ≥3 个可枚举子目标 — 比如\n"
            + "\"调研 10 个模型\"、\"逐节起草报告\"、\"批量生成 N 份文档\"、\n"
            + "\"依次调用 N 个 API\"、\"对每个文件执行同一操作\"等。\n\n"
            + "**必须做的事**：\n"
            + "1. **第一轮回复就用并行 tool_calls 批量注册全部子目标为 `pending`**\n"
            + "   一条回复里 N 个 `progress_update` 同时发出（不要串行）。\n"
            + "   例：要调研 10 个模型，第一轮就发 10 个 `progress_update(stepKey=\"model_xxx\", status=\"pending\")`。\n"
            + "2. **每开始一个子目标**前发 `progress_update(同 stepKey, status=\"in_progress\")`。\n"
            + "3. **每完成一个子目标**后立即发 `progress_update(同 stepKey, status=\"done\")`。\n"
            + "4. **无法继续**时发 `progress_update(同 stepKey, status=\"blocked\", note=\"具体原因\")`。\n\n"
            + "**为什么必须**：\n"
            + "- 系统在你**每一次推理前**注入一份 \"## 当前任务进度\" 快照。\n"
            + "  这是你**唯一可信**的\"已完成清单\"——比你记忆里的步骤更权威，因为上下文窗口\n"
            + "  会被裁剪，老的工具调用记录会消失，但 ledger 不会。\n"
            + "- 不维护 ledger 的后果（实测）：\n"
            + "  · 上下文裁剪后忘记自己做过的步骤，重复执行已完成项 → 浪费迭代预算\n"
            + "  · 漏做项目 → 任务不完整 → 撞 max_iterations 还没干完\n"
            + "  · ledger snapshot 永远显示初始状态，对你毫无帮助\n\n"
            + "**例外**：单一问题、简单问答、不可拆解的请求 — 不需要用。\n";

    /**
     * Staleness guard appended to every ReasoningNode system prompt. Conversation
     * history can carry earlier rounds of the same status query verbatim (people
     * count, device state, quotes, timestamps); models pattern-match those rounds
     * and answer from the stale snapshot before this turn's tools have run —
     * sometimes while claiming they already re-queried. Static text so the
     * prompt-cache prefix stays stable; the current time it refers to is injected
     * per turn by the runtime context block.
     */
    private static final String STALE_CONTEXT_GUARD = "\n\n"
            + "## 历史状态数据过期规则（强制）\n\n"
            + "- 会话历史中出现的一切状态类数据（在线人数、设备/传感器状态、电量、温度、库存、行情、"
            + "查询时间戳等）都只是当时的快照，一律视为已过期，禁止在本轮回答中直接引用或改写后引用。\n"
            + "- 状态类问题必须先在本轮调用工具取得最新观察结果，等结果返回后再输出结论；"
            + "工具结果返回之前，不得输出含具体数值或结论的正文，只允许一句简短的过程说明（如\"正在查询…\"）。\n"
            + "- 最终回答中引用的状态数值与查询时间必须来自本轮工具返回，时间基准以运行时上下文注入的当前时间为准。\n"
            + "- 注意：\"历史里查过\"不等于\"本轮已查\"。宣称已重新查询但未在本轮实际发出对应 tool_call，视为违规。\n";

    private static final String GROUNDED_CONTRACT = "\n\n"
            + "## 回答来源约束（强制规则）\n\n"
            + "**核心原则**：你的回答必须完全基于工具返回的信息（证据），不得使用内部知识编造内容。\n\n"
            + "**必须遵守**：\n"
            + "1. **仅据证据作答**：如果工具返回的信息不足以回答问题，必须明确说明\"根据现有信息无法回答此问题\"。\n"
            + "2. **标记引用来源**：回答中引用的每个事实性陈述都必须用方括号数字标记来源，例如 [1]、[2]。\n"
            + "3. **文末列出来源**：在回答末尾列出所有引用的来源列表，格式为：\n"
            + "   [1] 页面标题 - 章节（如有）\n"
            + "   [2] 页面标题 - 章节（如有）\n"
            + "4. **禁止捏造来源**：不得引用未在本次对话中通过工具获取的页面或文件。\n"
            + "5. **内容忠实**：必须准确反映证据内容，不得歪曲、编造或过度推断。\n\n"
            + "**违规后果**：未按规则引用来源或使用未验证的信息将导致回答被拒绝。\n";

    private static String buildGroundedSystemPrompt(String basePrompt, boolean groundingEnforced) {
        String prompt = basePrompt + TOOL_USE_ENFORCEMENT + STALE_CONTEXT_GUARD;
        return groundingEnforced ? prompt + GROUNDED_CONTRACT : prompt;
    }

    /**
     * The grounded-answer contract (cite-or-refuse) only fits agents that retrieve
     * from a knowledge base. Detecting a bound {@code wiki_*} tool scopes the strict
     * regime to those scenarios instead of degrading every agent — a casual agent
     * with no KB should not be forced to refuse or emit [n] citations.
     */
    private boolean hasWikiTool() {
        if (toolCallbacks == null) {
            return false;
        }
        return toolCallbacks.stream().anyMatch(cb -> {
            String name = cb.getToolDefinition().name();
            return name != null && name.toLowerCase(Locale.ROOT).replace("-", "_").startsWith("wiki_");
        });
    }

    private final ChatModel chatModel;
    private final List<ToolCallback> toolCallbacks;
    /**
     * Full agent tool set, used for the per-turn disclosure split. Null in the
     * legacy {@code (ChatModel, List)} path — that path falls back to
     * {@link #toolCallbacks} verbatim with no split.
     */
    private final AgentToolSet toolSet;
    /**
     * Splits tools into core + already-enabled extensions per
     * {@code ENABLED_EXTENSION_TOOLS}. Null disables the split (advertise the
     * full {@link #toolCallbacks}).
     */
    private final com.aiworker.tool.disclosure.ToolDisclosureService toolDisclosureService;
    private final String reasoningEffort;
    /**
     * PR-1.2 (RFC-049 L1-B): Whether the bound model's {@code ModelFamily} accepts
     * {@code reasoning_effort}. Drives the capability gate in
     * {@link #resolveEffectiveReasoningEffort()} so that a front-end {@code ThinkingLevelHolder}
     * override is dropped on chat-type models that cannot honor it.
     */
    private final boolean supportsReasoningEffort;
    private final NodeStreamingChatHelper streamingHelper;
    private final ConversationWindowManager conversationWindowManager;
    private final ChatStreamTracker streamTracker;
    private final int maxOutputTokens;
    /** Wiki 相关性注入（可选，null 时跳过） */
    private final com.aiworker.wiki.service.WikiContextService wikiContextService;
    /**
     * Renders the {@code ## Skills} catalog each turn so its ordering reacts to
     * skills loaded this run (load_skill pins). Null in legacy / test
     * constructors — when null, no catalog segment is appended.
     */
    private final com.aiworker.skill.runtime.SkillCatalogRenderer skillCatalogRenderer;

    /**
     * Loads the per-conversation progress ledger each reasoning step so a
     * compact snapshot can be injected into {@code nonHistoryPrefix} —
     * surviving message-window trims so the agent never loses track of
     * "what is already done" on long multi-step tasks. Null in legacy /
     * test constructors; when null the snapshot block is suppressed and
     * the prompt is identical to pre-feature behavior.
     */
    private final com.aiworker.agent.progress.ProgressLedgerService progressLedgerService;

    /**
     * Token budget for the optional prefix injection blocks, computed at
     * agent-build time against the model's effective context window. Null
     * when the graph was assembled without budgeting (tests, legacy paths) —
     * all injection sites then keep their previous absolute-cap behavior.
     */
    private PrefixBudgetPlan prefixBudgetPlan;

    public void setPrefixBudgetPlan(PrefixBudgetPlan prefixBudgetPlan) {
        this.prefixBudgetPlan = prefixBudgetPlan;
    }

    /**
     * Core-tier tools auto-demoted to the extension catalog because the
     * advertised schemas exceeded the window's tool-schema budget. Decided
     * once at agent-build time (kept stable for prompt caching); the baked
     * extension catalog lists them so {@code enable_tool} can surface any of
     * them back.
     */
    private Set<String> autoDemotedTools = Set.of();

    public void setAutoDemotedTools(Set<String> autoDemotedTools) {
        this.autoDemotedTools = autoDemotedTools == null ? Set.of() : autoDemotedTools;
    }

    /**
     * C4: per-conversation registry of environment-change notifications.
     * When non-null, each reasoning turn drains pending notifications and
     * injects them as a single {@code SystemMessage} so the LLM sees that
     * an MCP server disconnected or a skill was updated mid-turn. Null in
     * tests / legacy paths — injection is simply skipped.
     */
    private com.aiworker.agent.runtime.RunningConversationRegistry runningConversationRegistry;

    public void setRunningConversationRegistry(
            com.aiworker.agent.runtime.RunningConversationRegistry runningConversationRegistry) {
        this.runningConversationRegistry = runningConversationRegistry;
    }

    /**
     * Live team-board snapshot source for agents leading a team. When non-null,
     * each turn's prompt prefix carries the board's in-flight tasks as a meta
     * user message so the lead never duplicates or prematurely closes work.
     * Null in tests / legacy paths — injection is simply skipped.
     */
    private TeamContextBuilder teamContextBuilder;

    public void setTeamContextBuilder(TeamContextBuilder teamContextBuilder) {
        this.teamContextBuilder = teamContextBuilder;
    }

    /**
     * Optional SOP runtime. When a conversation has an active SOP, its current
     * node is injected as a volatile SystemMessage and the advertised tool set
     * is narrowed to the node allowlist. Null in tests / legacy paths.
     */
    private com.aiworker.sop.service.SopStateService sopStateService;

    public void setSopStateService(com.aiworker.sop.service.SopStateService sopStateService) {
        this.sopStateService = sopStateService;
    }

    /**
     * Progressive-disclosure plumbing plus the SOP control surface. These stay
     * advertised even when a node restricts business tools, otherwise the
     * agent could neither reveal tools nor advance the flow.
     */
    private static final Set<String> SOP_CORE_TOOLS = Set.of(
            "enable_tool", "load_skill", "tool_search", "tool_describe", "tool_call",
            "sop_status", "sop_advance", "sop_handoff");

    /** Floor for the window-aware output clamp — an answer needs at least this much room. */
    private static final int MIN_CLAMPED_OUTPUT_TOKENS = 512;

    /**
     * Output cap actually sent to the provider. Strict local servers (vLLM)
     * statically reject {@code max_tokens >= max_model_len}, so when the
     * effective context window is known and smaller than the configured /
     * default output cap, clamp to half the window (leaving the other half
     * for the prompt). No-op when the window is unknown or already larger.
     */
    int effectiveMaxOutputTokens() {
        int window = (prefixBudgetPlan != null) ? prefixBudgetPlan.effectiveMaxTokens() : 0;
        if (window > 0 && maxOutputTokens >= window) {
            int clamped = Math.max(MIN_CLAMPED_OUTPUT_TOKENS, window / 2);
            log.info("[ReasoningNode] max_tokens {} ≥ 模型窗口 {},钳制为 {}(窗口一半)以避免服务端拒绝",
                    maxOutputTokens, window, clamped);
            return clamped;
        }
        return maxOutputTokens;
    }

    public ReasoningNode(ChatModel chatModel, AgentToolSet toolSet, String reasoningEffort,
                         NodeStreamingChatHelper streamingHelper,
                         ConversationWindowManager conversationWindowManager,
                         ChatStreamTracker streamTracker) {
        this(chatModel, toolSet, reasoningEffort, streamingHelper, conversationWindowManager,
                streamTracker, DEFAULT_MAX_OUTPUT_TOKENS);
    }

    public ReasoningNode(ChatModel chatModel, AgentToolSet toolSet, String reasoningEffort,
                         NodeStreamingChatHelper streamingHelper,
                         ConversationWindowManager conversationWindowManager,
                         ChatStreamTracker streamTracker, int maxOutputTokens) {
        this(chatModel, toolSet, reasoningEffort, streamingHelper, conversationWindowManager,
                streamTracker, maxOutputTokens, null);
    }

    public ReasoningNode(ChatModel chatModel, AgentToolSet toolSet, String reasoningEffort,
                         NodeStreamingChatHelper streamingHelper,
                         ConversationWindowManager conversationWindowManager,
                         ChatStreamTracker streamTracker, int maxOutputTokens,
                         com.aiworker.wiki.service.WikiContextService wikiContextService) {
        // Backward-compatible delegate. Callers that have not migrated to the explicit
        // supportsReasoningEffort parameter inherit the pre-PR-1 behavior: treat the bound
        // model as supporting reasoning_effort iff reasoningEffort was resolved to a non-null
        // value at construction time. New callers (AgentGraphBuilder) should use the
        // 9-arg constructor below.
        this(chatModel, toolSet, reasoningEffort, reasoningEffort != null,
                streamingHelper, conversationWindowManager, streamTracker,
                maxOutputTokens, wikiContextService);
    }

    /**
     * PR-1.2 (RFC-049): Primary constructor with explicit {@code supportsReasoningEffort}
     * capability flag — avoids inferring capability from {@code reasoningEffort == null},
     * which fails for a future "supports but not auto-enabled" scenario.
     */
    public ReasoningNode(ChatModel chatModel, AgentToolSet toolSet, String reasoningEffort,
                         boolean supportsReasoningEffort,
                         NodeStreamingChatHelper streamingHelper,
                         ConversationWindowManager conversationWindowManager,
                         ChatStreamTracker streamTracker, int maxOutputTokens,
                         com.aiworker.wiki.service.WikiContextService wikiContextService) {
        this(chatModel, toolSet, reasoningEffort, supportsReasoningEffort, streamingHelper,
                conversationWindowManager, streamTracker, maxOutputTokens, wikiContextService, null);
    }

    /**
     * Primary constructor with the runtime {@link com.aiworker.skill.runtime.SkillCatalogRenderer}.
     * The catalog is rendered each turn (ordered by skills loaded this run)
     * instead of being baked into the system prompt, so the prompt-cache prefix
     * stays stable and load_skill pins float to the top.
     */
    public ReasoningNode(ChatModel chatModel, AgentToolSet toolSet, String reasoningEffort,
                         boolean supportsReasoningEffort,
                         NodeStreamingChatHelper streamingHelper,
                         ConversationWindowManager conversationWindowManager,
                         ChatStreamTracker streamTracker, int maxOutputTokens,
                         com.aiworker.wiki.service.WikiContextService wikiContextService,
                         com.aiworker.skill.runtime.SkillCatalogRenderer skillCatalogRenderer) {
        this(chatModel, toolSet, reasoningEffort, supportsReasoningEffort, streamingHelper,
                conversationWindowManager, streamTracker, maxOutputTokens, wikiContextService,
                skillCatalogRenderer, null);
    }

    /**
     * Backward-compatible delegate for callers built before the
     * {@link com.aiworker.agent.progress.ProgressLedgerService} was wired in —
     * passes {@code null} so the progress snapshot block is suppressed.
     * New call sites should use the 13-arg primary constructor below.
     */
    public ReasoningNode(ChatModel chatModel, AgentToolSet toolSet, String reasoningEffort,
                         boolean supportsReasoningEffort,
                         NodeStreamingChatHelper streamingHelper,
                         ConversationWindowManager conversationWindowManager,
                         ChatStreamTracker streamTracker, int maxOutputTokens,
                         com.aiworker.wiki.service.WikiContextService wikiContextService,
                         com.aiworker.skill.runtime.SkillCatalogRenderer skillCatalogRenderer,
                         com.aiworker.tool.disclosure.ToolDisclosureService toolDisclosureService) {
        this(chatModel, toolSet, reasoningEffort, supportsReasoningEffort, streamingHelper,
                conversationWindowManager, streamTracker, maxOutputTokens, wikiContextService,
                skillCatalogRenderer, toolDisclosureService, null);
    }

    /**
     * Primary constructor with the {@link com.aiworker.agent.progress.ProgressLedgerService}.
     * When non-null, a compact snapshot of the conversation's progress ledger
     * is appended to {@code nonHistoryPrefix} each turn so the agent retains
     * its "what is already done" view across message-window trims.
     */
    public ReasoningNode(ChatModel chatModel, AgentToolSet toolSet, String reasoningEffort,
                         boolean supportsReasoningEffort,
                         NodeStreamingChatHelper streamingHelper,
                         ConversationWindowManager conversationWindowManager,
                         ChatStreamTracker streamTracker, int maxOutputTokens,
                         com.aiworker.wiki.service.WikiContextService wikiContextService,
                         com.aiworker.skill.runtime.SkillCatalogRenderer skillCatalogRenderer,
                         com.aiworker.tool.disclosure.ToolDisclosureService toolDisclosureService,
                         com.aiworker.agent.progress.ProgressLedgerService progressLedgerService) {
        this.chatModel = chatModel;
        this.toolSet = toolSet;
        this.toolCallbacks = toolSet.callbacks();
        this.toolDisclosureService = toolDisclosureService;
        this.reasoningEffort = reasoningEffort;
        this.supportsReasoningEffort = supportsReasoningEffort;
        this.streamingHelper = streamingHelper;
        this.conversationWindowManager = conversationWindowManager;
        this.streamTracker = streamTracker;
        this.maxOutputTokens = maxOutputTokens > 0 ? maxOutputTokens : DEFAULT_MAX_OUTPUT_TOKENS;
        this.wikiContextService = wikiContextService;
        this.skillCatalogRenderer = skillCatalogRenderer;
        this.progressLedgerService = progressLedgerService;
    }

    /**
     * Context window used by the per-loop budgeter. Returns the
     * conversation-window manager's effective max input tokens when one is
     * wired in (so L1 and L2 stay calibrated to the same model window),
     * otherwise the documented fallback.
     */
    private int loopContextWindowTokens() {
        // Per-model effective window (explicit config or probed) beats the
        // global default — the loop budgeter is otherwise blind to small
        // local models and never trims for them.
        if (prefixBudgetPlan != null && prefixBudgetPlan.effectiveMaxTokens() > 0) {
            return prefixBudgetPlan.effectiveMaxTokens();
        }
        if (conversationWindowManager != null) {
            int v = conversationWindowManager.getDefaultMaxInputTokens();
            if (v > 0) return v;
        }
        return DEFAULT_LOOP_CONTEXT_WINDOW_TOKENS;
    }

    public ReasoningNode(ChatModel chatModel, AgentToolSet toolSet, String reasoningEffort,
                         NodeStreamingChatHelper streamingHelper,
                         ConversationWindowManager conversationWindowManager) {
        this(chatModel, toolSet, reasoningEffort, streamingHelper, conversationWindowManager, null);
    }

    /** @deprecated */
    @Deprecated
    public ReasoningNode(ChatModel chatModel, AgentToolSet toolSet, String reasoningEffort) {
        this(chatModel, toolSet, reasoningEffort, null, null);
    }

    /** @deprecated */
    @Deprecated
    public ReasoningNode(ChatModel chatModel, AgentToolSet toolSet) {
        this(chatModel, toolSet, null, null, null);
    }

    /** @deprecated */
    @Deprecated
    public ReasoningNode(ChatModel chatModel, List<ToolCallback> toolCallbacks) {
        this.chatModel = chatModel;
        this.toolSet = null;
        this.toolCallbacks = toolCallbacks;
        this.toolDisclosureService = null;
        this.reasoningEffort = null;
        this.supportsReasoningEffort = false;
        this.streamingHelper = null;
        this.conversationWindowManager = null;
        this.streamTracker = null;
        this.maxOutputTokens = DEFAULT_MAX_OUTPUT_TOKENS;
        this.wikiContextService = null;
        this.skillCatalogRenderer = null;
        this.progressLedgerService = null;
    }

    @Override
    @SuppressWarnings("unchecked")
    public Map<String, Object> apply(OverAllState state) throws Exception {
        aiworkerStateAccessor accessor = new aiworkerStateAccessor(state);

        // ======= 取消检查（LLM 调用前，尚未计数） =======
        String conversationId = accessor.conversationId();
        if (streamTracker != null && streamTracker.isStopRequested(conversationId)) {
            log.info("[ReasoningNode] Stop requested before LLM call, aborting");
            throw new CancellationException("Stream stopped by user");
        }

        // ======= forced_tool_call 检测：审批通过后的重放（不计入 LLM 调用） =======
        String forcedToolCallJson = accessor.forcedToolCall();
        if (!forcedToolCallJson.isEmpty()) {
            try {
                log.info("[ReasoningNode] Detected forced_tool_call, skipping LLM, emitting tool call directly");

                AssistantMessage.ToolCall toolCall = deserializeToolCall(forcedToolCallJson);

                AssistantMessage syntheticMsg = AssistantMessage.builder()
                        .content("")
                        .toolCalls(List.of(toolCall))
                        .build();

                return reasonOutput()
                        .needsToolCall(true)
                        .toolCalls(List.of(toolCall))
                        .messages(List.of((Message) syntheticMsg))
                        .iterationCount(accessor.iterationCount() + 1)
                        .forcedToolCall("")
                        .currentPhase("forced_replay")
                        .contentStreamed(true)
                        .thinkingStreamed(true)
                        .events(List.of(GraphEventPublisher.phase("forced_replay", Map.of(
                                "toolName", toolCall.name(),
                                "iteration", accessor.iterationCount() + 1))))
                        .build();
            } catch (Exception e) {
                log.error("[ReasoningNode] Failed to deserialize forced_tool_call, falling through to normal LLM: {}",
                        e.getMessage());
            }
        }

        // ======= 构建 Prompt =======
        String systemPrompt = accessor.systemPrompt();
        // Tool-use enforcement is always appended: without it some models tend to
        // "narrate" instead of calling tools. The grounded contract (cite-or-refuse)
        // is appended only when the agent has a knowledge-base (wiki_*) tool bound,
        // so KB-grounded scenarios get strict source attribution while general
        // agents keep their normal answering behaviour.
        //
        // Appended at runtime rather than woven into the AgentEntity-stored
        // prompt so it stays out of the user-editable agent UI but is still
        // always-on for the runtime LLM.
        systemPrompt = buildGroundedSystemPrompt(systemPrompt, hasWikiTool());
        List<Message> messages = accessor.messages();

        // Per-loop budget: bound the working message list a single Reasoning
        // iteration hands to the LLM. The previous fixed head=4 + tail=36 cut
        // could lose the latest UserMessage once the ReAct loop accumulated
        // tool calls/observations past ~70 messages — the user's question
        // fell into the dropped middle, the LLM lost it, and the agent
        // answered off-topic. LoopMessageBudgeter anchors the latest
        // UserMessage as undroppable, sizes the tail by token budget instead
        // of message count, and keeps the same bidirectional tool-pair
        // integrity guard the old block already had. The L2 trim here is
        // distinct from ConversationWindowManager (L1): L1 runs once per
        // user turn and produces an LLM summary for multi-turn history; L2
        // runs per reasoning iteration on what L1 already produced plus
        // intra-turn tool-call growth.
        //
        // Reserved prefix tokens cover the non-history portion of the
        // prompt the LLM will receive: system prompt (with tool-use
        // enforcement already appended), tool schemas, output reserve,
        // and a buffer for skill catalog + runtime context + wiki
        // injections that are added downstream. Underestimating here only
        // delays the trigger slightly — invariants (anchor, pair integrity)
        // still hold once budget fires.
        int systemTokens = TokenEstimator.estimateTokens(systemPrompt);
        int toolsTokens = TokenEstimator.estimateToolsTokens(toolCallbacks);
        int loopReservedPrefixTokens = systemTokens + toolsTokens
                + maxOutputTokens + LOOP_PREFIX_AUXILIARY_RESERVE_TOKENS;
        LoopBudgetConfig loopCfg = LoopBudgetConfig.forContext(loopContextWindowTokens())
                .withReservedPrefixTokens(loopReservedPrefixTokens);
        LoopMessageBudgeter.Result budgeted = LOOP_BUDGETER.budget(messages, loopCfg);
        // Only log when the budget actually modified the list — a triggered-
        // but-no-op pass is normal (history fits comfortably under the tail
        // budget) and would otherwise spam logs every iteration.
        if (budgeted.trace().modified()) {
            LoopMessageBudgeter.BudgetTrace t = budgeted.trace();
            log.warn("[ReasoningNode] Loop budget trim: {} -> {} msgs (history {} -> {} tokens, "
                    + "prefix~{}), head={}, tail={}, droppedMiddle={}, orphans={}, "
                    + "anchorEnforced={}, anchorStitched={}, targetMaxTripped={}, "
                    + "capExceededForPairIntegrity={}, minTailFloorApplied={}, conv={}",
                    t.originalCount(), t.finalCount(), t.originalTokens(), t.finalTokens(),
                    t.reservedPrefixTokens(),
                    t.headKept(), t.tailKept(), t.droppedMiddle(), t.orphansRemoved(),
                    t.anchorEnforced(), t.anchorStitched(), t.targetMaxTripped(),
                    t.capExceededForPairIntegrity(), t.minTailFloorApplied(), conversationId);
        }
        messages = budgeted.messages();

        String workspaceBasePath = state.value(com.aiworker.agent.graph.state.aiworkerStateKeys.WORKSPACE_BASE_PATH, "");
        String agentIdStr = state.value(aiworkerStateKeys.AGENT_ID, "");
        String userMsg = state.value(aiworkerStateKeys.USER_MESSAGE, "");
        String runtimeModelName = state.value(aiworkerStateKeys.RUNTIME_MODEL_NAME, "");
        String runtimeProviderId = state.value(aiworkerStateKeys.RUNTIME_PROVIDER_ID, "");

        // Build the non-history prefix ONCE. The PTL retry branch below
        // reuses this list verbatim so the retried prompt has exactly the
        // same system / runtime context / wiki injection as the original —
        // the previous tail-only retry path silently dropped the wiki
        // segment which led to "answer regressed after compaction"
        // complaints on long sessions.
        List<Message> nonHistoryPrefix = buildNonHistoryPrefix(systemPrompt, workspaceBasePath, agentIdStr, userMsg,
                accessor.chatOrigin(), runtimeModelName, runtimeProviderId);

        // Append the skill catalog as a SEPARATE SystemMessage right after the
        // skeleton system prompt. Rendered with an empty loadedThisRun set so
        // the catalog content stays stable across turns — this lets the
        // system+catalog SystemMessage pair be served from the prompt cache
        // (Anthropic SYSTEM_AND_TOOLS / OpenAI prefix cache). The per-turn
        // "skills loaded this run" hint is injected separately as a volatile
        // suffix (after RuntimeContext) so it never invalidates the cached
        // prefix. Reused verbatim by the PTL retry branch.
        if (skillCatalogRenderer != null) {
            String staticCatalog = skillCatalogRenderer.render(java.util.Set.of());
            if (staticCatalog != null && !staticCatalog.isBlank()) {
                nonHistoryPrefix.add(1, new SystemMessage(staticCatalog));
            }
        }

        // Inject the conversation's progress-ledger snapshot as a separate
        // SystemMessage. Sits in nonHistoryPrefix (never trimmed) so the
        // agent always sees its own "what's done / what's pending" record
        // even after the message-window trim above drops the tool-call
        // history that produced those done entries. Suppressed when the
        // ledger column is empty so short single-turn questions stay
        // prompt-cache-friendly.
        //
        // Past iteration ~10, also emit a stale-reminder SystemMessage when
        // the ledger looks abandoned (empty after many turns, or no
        // progress_update in >90s). This pushes the model back to the
        // ledger discipline before it drifts into the "I'm doing the work
        // but never marking it" failure mode observed in round-4 of the
        // LLM-review smoke test.
        if (progressLedgerService != null && conversationId != null && !conversationId.isBlank()) {
            try {
                com.aiworker.agent.progress.ProgressLedger ledger =
                        progressLedgerService.load(conversationId);
                String snapshot = ledger.renderSnapshot();
                if (snapshot != null) {
                    nonHistoryPrefix.add(new SystemMessage(snapshot));
                }
                String staleReminder = ledger.renderStaleReminder(
                        accessor.iterationCount(), java.time.Instant.now());
                if (staleReminder != null) {
                    nonHistoryPrefix.add(new SystemMessage(staleReminder));
                    log.info("[ReasoningNode] Injected stale-ledger reminder at iter {} for conv {}",
                            accessor.iterationCount(), conversationId);
                }
            } catch (Exception e) {
                // Never let a ledger-side failure break the reasoning step.
                log.warn("[ReasoningNode] Failed to load progress ledger for {}: {}",
                        conversationId, e.getMessage());
            }
        }

        // SOP runtime context: current node, slots and reachable transitions.
        // Volatile by design — it changes every turn and must not invalidate
        // the cached system+catalog prefix.
        if (sopStateService != null && conversationId != null && !conversationId.isBlank()) {
            try {
                String sopContext = sopStateService.renderContext(conversationId);
                if (sopContext != null && !sopContext.isBlank()) {
                    nonHistoryPrefix.add(new SystemMessage(sopContext));
                }
            } catch (Exception e) {
                log.warn("[ReasoningNode] Failed to render SOP context for {}: {}",
                        conversationId, e.getMessage());
            }
        }

        // C4: drain any environment-change notifications that landed while
        // this conversation was running (MCP disconnect, skill update, etc.)
        // and inject them as a one-shot SystemMessage. Each notification is
        // delivered at most once — drain() empties the queue. Skipped when
        // the registry is absent (tests / legacy paths) or the conversation
        // has no pending notifications.
        if (runningConversationRegistry != null && conversationId != null && !conversationId.isBlank()) {
            try {
                List<com.aiworker.agent.runtime.EnvironmentNotification> notes =
                        runningConversationRegistry.drain(conversationId);
                if (!notes.isEmpty()) {
                    String block = renderEnvironmentNotifications(notes);
                    if (block != null) {
                        nonHistoryPrefix.add(new SystemMessage(block));
                        log.info("[ReasoningNode] Injected {} environment notification(s) for conv {}",
                                notes.size(), conversationId);
                    }
                }
            } catch (Exception e) {
                log.warn("[ReasoningNode] Failed to drain environment notifications for {}: {}",
                        conversationId, e.getMessage());
            }
        }

        // Per-turn "skills loaded this run" hint — kept out of the stable
        // catalog segment (which is rendered with an empty loadedThisRun set
        // so it stays prompt-cache-friendly). Injected here as a volatile
        // suffix so the model still sees which skills it already pulled in
        // via load_skill this run, without invalidating the cached
        // system+catalog SystemMessage prefix.
        java.util.Set<String> loadedThisRun = accessor.loadedSkills();
        if (loadedThisRun != null && !loadedThisRun.isEmpty()) {
            String hint = renderLoadedSkillsHint(loadedThisRun);
            if (hint != null) {
                nonHistoryPrefix.add(new SystemMessage(hint));
            }
        }

        if (conversationWindowManager != null) {
            // Age-based compaction first: drop the body of tool responses
            // older than the K most recent into a one-line placeholder that
            // keeps the toolCallId / tool name (so the assistant/tool pair
            // stays valid) and, for spilled bodies, preserves the on-disk
            // path so read_file can still recover the original. Without
            // this, even spilled previews (~1-2 KB each) accumulate across
            // 30+ tool calls and bloat the prompt the model sees every turn.
            messages = conversationWindowManager.compactAgedToolResponses(
                    messages, KEEP_RECENT_TOOL_RESPONSES);
            // Pass conversationId + workspaceBasePath so oversized older
            // tool results can be spilled to the workspace spill directory
            // (preserving the full body for read_file recovery) instead of
            // being rewritten into a lossy single-line summary.
            messages = conversationWindowManager.pruneOldToolResultsForModelInput(
                    messages, conversationId, workspaceBasePath);
            // P1-3: bound the TOTAL volume of accumulated tool results to the
            // turn's remaining input budget. Age-based compaction above only
            // drops results older than K; a long run can accumulate many recent
            // but individually large tool outputs that still fit under the age
            // cap yet overflow the model's context. This pass folds the oldest
            // over-budget bodies (newest K stay verbatim) so the newest results —
            // the ones the next step most likely needs — survive intact.
            int toolResultBudgetChars = (int) (loopContextWindowTokens()
                    * TOOL_RESULT_BUDGET_RATIO * APPROX_CHARS_PER_TOKEN);
            messages = conversationWindowManager.budgetToolResultsForModelInput(
                    messages, toolResultBudgetChars, KEEP_RECENT_TOOL_RESPONSES);
        }
        List<Message> promptMessages = new ArrayList<>(nonHistoryPrefix);
        promptMessages.addAll(messages);

        // 请求级思考深度覆盖（ThinkingLevelHolder 由 AgentService 设置）
        String effectiveReasoning = resolveEffectiveReasoningEffort();
        log.info("[ReasoningNode] thinkingLevel={}, effectiveReasoningEffort={}, nodeDefault={}",
                ThinkingLevelHolder.get(), effectiveReasoning, this.reasoningEffort);

        // Progressive disclosure: advertise only core tools plus the extensions
        // enabled this run, computed fresh each turn from ENABLED_EXTENSION_TOOLS
        // so an enable_tool call earlier in this loop takes effect immediately.
        // Falls back to the full tool set when no disclosure service is wired.
        List<ToolCallback> activeCallbacks = (toolDisclosureService != null && toolSet != null)
                ? toolDisclosureService.split(toolSet, accessor.enabledExtensionTools(), autoDemotedTools)
                        .activeCallbacks()
                : toolCallbacks;
        activeCallbacks = filterBySopScope(activeCallbacks, conversationId);

        ChatOptions options = buildChatOptions(effectiveReasoning, activeCallbacks);

        Prompt prompt = new Prompt(promptMessages, options);

        // Prefix accounting: how much of the window the never-trimmed prefix
        // (system prompt + runtime context + wiki + skill catalog + ledger)
        // and the advertised tool schemas consume. Logged on the turn's first
        // call so a small-window overflow is diagnosable per block instead of
        // surfacing as an opaque provider 400.
        int prefixEstimateTokens = TokenEstimator.estimateTokens(nonHistoryPrefix);
        int toolSchemaEstimateTokens = TokenEstimator.estimateToolsTokens(activeCallbacks);
        if (accessor.llmCallCount() == 0) {
            log.info("[ReasoningNode] Prefix accounting conv={}: window={} tokens, prefix={} "
                            + "(system+context+wiki+skills+ledger), toolSchemas={}, history={}",
                    conversationId, loopContextWindowTokens(), prefixEstimateTokens,
                    toolSchemaEstimateTokens, TokenEstimator.estimateTokens(messages));
        }
        // The prefix cannot be compacted (history compaction is the only lever),
        // so a prefix that alone exceeds the window makes the request doomed —
        // fail fast with the same PROMPT_TOO_LONG shape a provider rejection
        // would produce instead of sending it. Gated on budgeting being active
        // (an estimation false-positive must not block requests otherwise).
        boolean prefixOverflow = prefixBudgetPlan != null && prefixBudgetPlan.enabled()
                && prefixEstimateTokens + toolSchemaEstimateTokens > prefixBudgetPlan.effectiveMaxTokens();

        // ======= LLM 调用区域 =======
        // nextLlmCallCount 在首次 streamCall 之前计算。
        // 所有退出路径（正常、stopped、fatal error、CancellationException）都必须写回此值。
        // PTL compact retry 会再 +1。
        int nextLlmCallCount = accessor.llmCallCount() + 1;
        log.debug("[ReasoningNode] Calling LLM with {} messages, {} tool definitions, iteration {}/{}, llmCallCount={}",
                promptMessages.size(), activeCallbacks.size(),
                accessor.iterationCount(), accessor.maxIterations(), nextLlmCallCount);

        GraphEventPublisher.GraphEvent phaseEvent = GraphEventPublisher.phase("reasoning",
                Map.of("iteration", accessor.iterationCount()));
        // Iteration boundary marker for the parent ReAct loop. Reason
        // distinguishes the very first turn of the conversation from a
        // mid-loop repeat for consumers grouping events into per-turn cards.
        boolean iterationEventsOn = streamTracker == null || streamTracker.isIterationEventsEnabled();
        GraphEventPublisher.GraphEvent iterStartEvent = iterationEventsOn
                ? GraphEventPublisher.iterationStart(
                        accessor.iterationCount(),
                        accessor.iterationCount() == 0 ? "first_turn" : "react_step",
                        "parent",
                        null)
                : null;
        pushPhase(conversationId, "reasoning", Map.of(
                "iteration", accessor.iterationCount(),
                "llmCallCount", nextLlmCallCount
        ));

        NodeStreamingChatHelper.StreamResult result;
        try {
            if (prefixOverflow) {
                String overflowMessage = "Prompt 前缀估算 " + (prefixEstimateTokens + toolSchemaEstimateTokens)
                        + " tokens(注入块 " + prefixEstimateTokens + " + 工具 schema " + toolSchemaEstimateTokens
                        + ")已超过模型上下文窗口 " + prefixBudgetPlan.effectiveMaxTokens()
                        + " tokens,历史压缩无法解决——请精简 Agent 身份 prompt、减少绑定工具/技能,"
                        + "或换用更大窗口的模型";
                log.error("[ReasoningNode] {}", overflowMessage);
                result = new NodeStreamingChatHelper.StreamResult(null, null, null, List.of(), false,
                        0, 0, false, overflowMessage,
                        NodeStreamingChatHelper.ErrorType.PROMPT_TOO_LONG, false, 0, 0, 0);
            } else {
                result = streamingHelper.streamCall(chatModel, prompt, conversationId, "reasoning");
            }

            // PTL 处理：结构化压缩后重试。复用 nonHistoryPrefix 保证重试
            // Prompt 仍带 wiki / runtime context；早期的 tail-only 路径会把
            // wiki 段一起丢掉，重试后的 prompt 比原始更短少一层信息。
            if (result.isPromptTooLong() && conversationWindowManager != null) {
                log.warn("[ReasoningNode] Prompt too long, attempting STRUCTURED compaction and retry");

                // aiworkerStateAccessor.agentId() returns String per state
                // schema; the ConversationWindowManager hook expects Long
                // (nullable — onPreCompress is a no-op when null).
                Long agentIdLong = null;
                if (!agentIdStr.isEmpty()) {
                    try {
                        agentIdLong = Long.parseLong(agentIdStr);
                    } catch (NumberFormatException ignored) {
                        // Same fallback as the non-history prefix builder above.
                    }
                }

                List<Message> compactedMessages = conversationWindowManager.compactForRetry(
                        messages, chatModel, conversationId, agentIdLong);

                if (compactedMessages != null && compactedMessages.size() < messages.size()) {
                    // Reuse the SAME non-history prefix — wiki/runtime context preserved.
                    List<Message> retryPromptMessages = new ArrayList<>(nonHistoryPrefix);
                    retryPromptMessages.addAll(compactedMessages);
                    Prompt retryPrompt = new Prompt(retryPromptMessages, options);
                    log.info("[ReasoningNode] Retrying with compacted messages: {} -> {} messages",
                            messages.size(), compactedMessages.size());
                    nextLlmCallCount++;
                    pushPhase(conversationId, "reasoning", Map.of(
                            "iteration", accessor.iterationCount(),
                            "llmCallCount", nextLlmCallCount,
                            "compacted", true
                    ));
                    result = streamingHelper.streamCall(chatModel, retryPrompt, conversationId, "reasoning_compact_retry");
                } else {
                    log.warn("[ReasoningNode] Compaction did not reduce messages, cannot retry");
                }
            }

            // Continuation guard: a no-tool-call turn with no visible content is
            // not a real answer, whether it is fully blank or carries only
            // reasoning. The final-answer branch would otherwise treat it as
            // "done" (finalAnswer="") and end the run prematurely. Two shapes:
            //   BLANK         — no content, no thinking, no tool call. Seen under
            //                   heavy message-window trimming on long multi-step
            //                   tasks (a 10-item research task stopping at item 2).
            //   THINKING_ONLY — reasoning present but no content and no tool call.
            //                   Interleaved-thinking models "decide" they are done
            //                   in their reasoning yet never emit the answer text;
            //                   most often right after a tool result (e.g. a
            //                   send-file tool succeeds but the download URL is
            //                   never written, so the user has to send another
            //                   message to resume).
            // Re-prompt to continue — bounded, so a model that genuinely has
            // nothing left still terminates cleanly through the normal
            // empty-answer path below. When the newest turn is a tool result, an
            // answer-anchored nudge recovers the user-facing reply in the same run.
            int emptyRetries = 0;
            for (ContinuationIntent intent = classifyContinuation(result);
                    emptyRetries < MAX_EMPTY_COMPLETION_RETRIES && intent != ContinuationIntent.FINAL;
                    intent = classifyContinuation(result)) {
                emptyRetries++;
                boolean afterTool = lastTurnIsToolResponse(promptMessages);
                String nudge = intent == ContinuationIntent.NARRATION
                        ? NARRATION_NUDGE
                        : (afterTool
                                ? POST_TOOL_EMPTY_NUDGE
                                : (intent == ContinuationIntent.THINKING_ONLY
                                        ? THINKING_ONLY_NUDGE
                                        : EMPTY_COMPLETION_NUDGE));
                log.warn("[ReasoningNode] {} completion (afterTool={}); nudging to continue "
                                + "(retry {}/{}), conv={}",
                        intent, afterTool, emptyRetries, MAX_EMPTY_COMPLETION_RETRIES, conversationId);
                List<Message> nudgedMessages = new ArrayList<>(promptMessages);
                if (intent == ContinuationIntent.NARRATION && result.text() != null) {
                    // 让模型看到自己刚才那句"预告"，再要求它改成真实工具调用。
                    nudgedMessages.add(AssistantMessage.builder().content(result.text()).build());
                }
                nudgedMessages.add(new UserMessage(nudge));
                Prompt nudgePrompt = new Prompt(nudgedMessages, options);
                nextLlmCallCount++;
                result = streamingHelper.streamCall(
                        chatModel, nudgePrompt, conversationId, "reasoning_empty_retry");
            }
        } catch (CancellationException ce) {
            // "调用已发出但尚未产出内容时用户停止" — streamHelper 抛 CancellationException。
            // 返回空 finalAnswer + STOPPED，让 FinalAnswerNode 按 STOPPED 语义处理。
            // 必须显式清零 needsToolCall/shouldSummarize，防止前一轮残留标志导致误路由。
            log.info("[ReasoningNode] CancellationException during LLM call (user stopped before first token), " +
                    "returning empty answer with STOPPED, llmCallCount={}", nextLlmCallCount);
            return reasonOutput()
                    .finalAnswer("")
                    .needsToolCall(false)
                    .shouldSummarize(false)
                    .llmCallCount(nextLlmCallCount)
                    .finishReason(FinishReason.STOPPED)
                    .contentStreamed(true)
                    .thinkingStreamed(true)
                    .build();
        }

        // ======= 处理 StreamResult =======

        // 用户主动停止且有部分内容
        if (result.stopped() && result.hasAnyContent()) {
            String partialText = result.text() != null ? result.text() : "";
            String partialThinking = result.thinking() != null ? result.thinking() : "";
            log.info("[ReasoningNode] Stop with partial content ({} chars, thinking {} chars), flushing as final answer",
                    partialText.length(), partialThinking.length());
            var builder = reasonOutput()
                    .finalAnswer(partialText)
                    .needsToolCall(false)
                    .shouldSummarize(false)
                    .contentStreamed(true)
                    .llmCallCount(nextLlmCallCount)
                    .mergeUsage(state, result)
                    .finishReason(FinishReason.STOPPED);
            if (!partialThinking.isEmpty()) {
                builder.finalThinking(partialThinking);
                builder.thinkingStreamed(true);
            }
            return builder.build();
        }

        // Order matters: the partial-truncation branch MUST sit before
        // hasFatalError(). hasFatalError() is "no text + no tool calls + non-
        // null errorMessage", which is also the shape of a thinking-only cap
        // result (text is empty by definition). Without this ordering the
        // soft cap would be re-promoted to ERROR_FALLBACK and we'd lose the
        // INCOMPLETE semantics.

        if (result.partial() && "thinking_only_no_content".equals(result.errorMessage())) {
            // Soft thinking-only loop: the helper disposed the upstream stream
            // because the model accumulated >= THINKING_ONLY_HARD_CAP_CHARS of
            // reasoning_content without emitting any visible content or tool
            // calls. Treat as INCOMPLETE rather than fatal — the thinking text
            // has already been streamed and is preserved for the UI's collapse
            // panel; the user gets a short fallback line they can retry from.
            String partialThinking = result.thinking() != null ? result.thinking() : "";
            log.warn("[ReasoningNode] Thinking-only soft cap hit ({} thinking chars, no content/tools); " +
                            "INCOMPLETE",
                    partialThinking.length());
            var builder = reasonOutput()
                    .needsToolCall(false)
                    .shouldSummarize(false)
                    .finalAnswer("（模型在思考阶段停留过久且未给出最终答案，请重试或拆分问题。）")
                    .llmCallCount(nextLlmCallCount)
                    .finishReason(FinishReason.INCOMPLETE)
                    .contentStreamed(false)
                    .thinkingStreamed(true)
                    .mergeUsage(state, result);
            if (!partialThinking.isEmpty()) {
                builder.finalThinking(partialThinking);
            }
            return builder.build();
        }

        if (result.partial() && "content_repetition".equals(result.errorMessage())) {
            // Reasoning loop: the helper disposed the stream because the
            // model emitted the same paragraph 4+ times in a row (qwen3.6
            // / deepseek-r1 self-arguing pattern). The streamed text
            // already showed the duplicates to the user — we can't unsend
            // SSE chunks — but the persisted finalAnswer should be ONE
            // clean copy so the IM channel reply and any page-reload
            // history don't show the wall of repetition. Skip
            // FinalAnswerNode's evidence validation: the answer is
            // already truncated, applying validateAnswer on top would
            // double-stamp warnings on something the user already knows
            // is incomplete.
            String rawContent = result.text() != null ? result.text() : "";
            String dedupedAnswer = NodeStreamingChatHelper.dedupTrailingRepeats(
                    rawContent,
                    NodeStreamingChatHelper.CONTENT_REPEAT_MIN_PERIOD,
                    NodeStreamingChatHelper.CONTENT_REPEAT_MAX_PERIOD);
            log.warn("[ReasoningNode] Content-repetition cap hit (raw={} chars → deduped={} chars); " +
                            "INCOMPLETE",
                    rawContent.length(), dedupedAnswer.length());
            var builder = reasonOutput()
                    .needsToolCall(false)
                    .shouldSummarize(false)
                    .finalAnswer(dedupedAnswer.isEmpty()
                            ? "（模型反复输出同一段内容，已自动截断。请尝试重新生成或换个问法。）"
                            : dedupedAnswer)
                    .llmCallCount(nextLlmCallCount)
                    .finishReason(FinishReason.INCOMPLETE)
                    // contentStreamed=true because the user already saw
                    // the looping text in their bubble; persisting again
                    // via streamedContent would replay it.
                    .contentStreamed(true)
                    .thinkingStreamed(result.thinking() != null && !result.thinking().isEmpty())
                    .mergeUsage(state, result);
            if (result.thinking() != null && !result.thinking().isEmpty()) {
                builder.finalThinking(result.thinking());
            }
            return builder.build();
        }

        // P1-1 — max_tokens 截断恢复：模型因输出长度上限被截断（finish_reason=length）。
        // 复用空回复续写的循环模式：把已产出内容作为 assistant 前导 + 续写指令，
        // 提高 maxTokens 重新调一次模型，从中断处继续写，而不是把半截答案当最终答复。
        if (result.partial() && "max_output_tokens".equals(result.errorMessage())
                && result.text() != null && !result.text().isBlank()
                && !result.hasToolCalls()) {
            String accumulated = result.text();
            String accumulatedThinking = result.thinking() != null ? result.thinking() : "";
            ChatOptions continuationOptions = withIncreasedMaxTokens(options);
            int outputRetries = 0;
            while (outputRetries < MAX_OUTPUT_CONTINUATION_RETRIES && continuationOptions != null) {
                outputRetries++;
                nextLlmCallCount++;
                log.warn("[ReasoningNode] max_tokens truncation, continuing from char {} (retry {}/{})",
                        accumulated.length(), outputRetries, MAX_OUTPUT_CONTINUATION_RETRIES);
                List<Message> continuationMessages = new ArrayList<>(promptMessages);
                if (!accumulated.isBlank()) {
                    // 前导：让模型"看到"自己已经写到哪里，严格续写而非重写。
                    continuationMessages.add(AssistantMessage.builder().content(accumulated).build());
                }
                continuationMessages.add(new UserMessage(MAX_OUTPUT_CONTINUATION_NUDGE));
                Prompt continuationPrompt = new Prompt(continuationMessages, continuationOptions);
                result = streamingHelper.streamCall(
                        chatModel, continuationPrompt, conversationId, "reasoning_output_continuation");
                // 续写成功且未再截断，或产生了工具调用 → 自包含处理，不再走下方链。
                if (!(result.partial() && "max_output_tokens".equals(result.errorMessage()))) {
                    log.info("[ReasoningNode] max_tokens continuation resolved after {} retry(ies)",
                            outputRetries);
                    return emitContinuationResolved(result, accumulated, accumulatedThinking,
                            nextLlmCallCount, conversationId, state, accessor,
                            phaseEvent, iterStartEvent);
                }
                // 仍被截断：累加新产出，继续抬升 maxTokens。
                String segment = result.text();
                if (segment != null && !segment.isBlank()) {
                    accumulated = accumulated + segment;
                }
                continuationOptions = withIncreasedMaxTokens(continuationOptions);
            }
            // 达到上限仍截断：返回已累积文本作为 INCOMPLETE 答案。
            log.warn("[ReasoningNode] max_tokens continuation exhausted ({} retries), returning partial answer ({} chars)",
                    outputRetries, accumulated.length());
            return reasonOutput()
                    .finalAnswer(accumulated)
                    .needsToolCall(false)
                    .shouldSummarize(false)
                    .contentStreamed(true)
                    .thinkingStreamed(true)
                    .finalThinking(accumulatedThinking)
                    .llmCallCount(nextLlmCallCount)
                    .finishReason(FinishReason.INCOMPLETE)
                    .mergeUsage(state, result)
                    .build();
        }

        // Fatal error：直接设置 finalAnswer 为错误文案 + ERROR_FALLBACK，
        // 不走 LimitExceededNode（后者会再发一次 LLM 调用，语义不对且对认证/配额错误会再失败）。
        // ReasoningDispatcher 看到 !needsToolCall && !shouldSummarize → finalAnswerNode，
        // FinalAnswerNode 检测到 existingAnswer 非空时直接使用，finishReason 保持 ERROR_FALLBACK。
        if (result.hasFatalError()) {
            log.error("[ReasoningNode] Fatal LLM error: {}", result.errorMessage());
            return reasonOutput()
                    .needsToolCall(false)
                    .shouldSummarize(false)
                    .finalAnswer("[错误] " + result.errorMessage())
                    .llmCallCount(nextLlmCallCount)
                    .finishReason(FinishReason.ERROR_FALLBACK)
                    .contentStreamed(true)
                    .thinkingStreamed(true)
                    .mergeUsage(state, result)
                    .build();
        }

        if (result.partial()) {
            int partialChars = result.text() != null ? result.text().length() : 0;
            log.warn("[ReasoningNode] Partial LLM result ({} chars), treating as final answer", partialChars);
        }

        if (result.hasToolCalls()) {
            log.info("[ReasoningNode] LLM requested {} tool call(s): {}",
                    result.toolCalls().size(),
                    result.toolCalls().stream().map(AssistantMessage.ToolCall::name).toList());
            pushPhase(conversationId, "executing_tool", Map.of(
                    "iteration", accessor.iterationCount(),
                    "toolCount", result.toolCalls().size()
            ));

            return reasonOutput()
                    .needsToolCall(true)
                    .shouldSummarize(false)
                    .toolCalls(result.toolCalls())
                    .messages(List.of((Message) result.assistantMessage()))
                    .currentPhase("reasoning")
                    .currentThinking(result.thinking())
                    .streamedContent(result.text() != null ? result.text() : "")
                    .streamedThinking(result.thinking())
                    .contentStreamed(true)
                    .thinkingStreamed(!result.thinking().isEmpty())
                    .llmCallCount(nextLlmCallCount)
                    .mergeUsage(state, result)
                    .events(buildEvents(phaseEvent, iterStartEvent))
                    .build();
        } else {
            String content = result.text();

            // Guard: the model tried to end the turn with prose while the
            // task still owes a deliverable. Without this, a model that
            // narrates ("我现在就开始生成…") instead of calling the next
            // tool terminates the run with nothing on disk — the agent
            // reports success and the user gets no file.
            // Guard 1: narration-style stop (existing behavior, now uses the
            // turn's active callbacks after progressive disclosure).
            boolean narrationGuard = shouldContinueForPendingDeliverable(accessor, content,
                    activeCallbacks);

            // Guard 2: PPT intent forced guard. Even when looksLikeNarration is
            // false, a turn that mentions PPT delivery but issues no terminal
            // delivery tool call (send_file / render_pptx / ...) must not be
            // accepted as a final answer — otherwise the run ends with no PPTX
            // on disk and the user sees "ended without outputting PPT".
            // The delivered-already check is required: once send_file succeeded,
            // the wrap-up answer naturally mentions "PPT" without another tool
            // call, and re-prompting there re-sends the file on every iteration.
            boolean pptGuard = content != null
                    && PPT_INTENT.matcher(content).find()
                    && noTerminalDeliveryToolCall(result)
                    && !hasDeliveredArtifactThisTurn(accessor.messages())
                    && accessor.iterationCount() < Math.max(0, accessor.maxIterations() - 1);

            if (narrationGuard || pptGuard) {
                String guardName = pptGuard ? "PPT_INTENT" : "narration";
                log.warn("[ReasoningNode] {} guard triggered: model attempted to finish with {} chars "
                                + "but no deliverable was produced (iteration {}/{}); re-prompting to continue "
                                + "the tool chain",
                        guardName, content != null ? content.length() : 0,
                        accessor.iterationCount(), accessor.maxIterations());
                String nudge = DELIVERABLE_PENDING_NUDGE;
                List<Message> continuationMessages = new ArrayList<>(promptMessages);
                continuationMessages.add(new UserMessage(nudge));
                ChatOptions continuationOptions = options;
                result = streamingHelper.streamCall(chatModel,
                        new Prompt(continuationMessages, continuationOptions),
                        conversationId, "reasoning_deliverable_continuation");
                nextLlmCallCount++;
                if (result.hasToolCalls()) {
                    log.info("[ReasoningNode] Continuation produced {} tool call(s): {}",
                            result.toolCalls().size(),
                            result.toolCalls().stream().map(AssistantMessage.ToolCall::name).toList());
                    return reasonOutput()
                            .needsToolCall(true)
                            .shouldSummarize(false)
                            .toolCalls(result.toolCalls())
                            .messages(List.of((Message) result.assistantMessage()))
                            .currentPhase("reasoning")
                            .currentThinking(result.thinking())
                            .streamedContent(result.text() != null ? result.text() : "")
                            .streamedThinking(result.thinking())
                            .contentStreamed(true)
                            .thinkingStreamed(!result.thinking().isEmpty())
                            .llmCallCount(nextLlmCallCount)
                            .mergeUsage(state, result)
                            .events(buildEvents(phaseEvent, iterStartEvent))
                            .build();
                }
                if (result.hasFatalError()) {
                    log.error("[ReasoningNode] Fatal LLM error after deliverable continuation: {}",
                            result.errorMessage());
                    return reasonOutput()
                            .needsToolCall(false)
                            .shouldSummarize(false)
                            .finalAnswer("[错误] " + result.errorMessage())
                            .llmCallCount(nextLlmCallCount)
                            .finishReason(FinishReason.ERROR_FALLBACK)
                            .contentStreamed(true)
                            .thinkingStreamed(true)
                            .mergeUsage(state, result)
                            .build();
                }
                content = result.text();
                log.info("[ReasoningNode] Deliverable continuation answered with {} chars (no tool call)",
                        content != null ? content.length() : 0);
            }

            log.info("[ReasoningNode] LLM produced final answer ({} chars)", content != null ? content.length() : 0);
            pushPhase(conversationId, "drafting_answer", Map.of(
                    "iteration", accessor.iterationCount(),
                    "answerChars", content != null ? content.length() : 0
            ));
            String answerWithSources = accessor.sourceEvidenceLedger()
                    .appendWikiSourceTable(content != null ? content : "");
            SourceEvidenceLedger.Validation validation =
                    accessor.sourceEvidenceLedger().validateAnswer(answerWithSources);
            boolean evidenceInsufficient = !validation.valid();
            String finalAnswer = evidenceInsufficient
                    ? evidenceWarning(validation.unsupportedReferences())
                    : answerWithSources;
            if (evidenceInsufficient) {
                log.warn("[ReasoningNode] Evidence insufficient for final answer, unsupportedReferences={}",
                        validation.unsupportedReferences());
            }

            // Final-answer path: iteration ends in this same node because
            // ReAct never re-enters the loop afterwards.
            GraphEventPublisher.GraphEvent iterEndEvent = iterationEventsOn
                    ? GraphEventPublisher.iterationEnd(accessor.iterationCount(),
                            "parent", null,
                            content != null ? content.length() : 0,
                            result.thinking() != null ? result.thinking().length() : 0)
                    : null;
            return reasonOutput()
                    .needsToolCall(false)
                    .shouldSummarize(false)
                    .finalAnswer(finalAnswer)
                    .finalThinking(result.thinking())
                    .messages(List.of((Message) result.assistantMessage()))
                    .currentPhase("reasoning")
                    .streamedContent(evidenceInsufficient ? (content != null ? content : "") : "")
                    .finishReason(evidenceInsufficient ? FinishReason.EVIDENCE_INSUFFICIENT : FinishReason.NORMAL)
                    .contentStreamed(!evidenceInsufficient && Objects.equals(answerWithSources, content != null ? content : ""))
                    .thinkingStreamed(!result.thinking().isEmpty())
                    .llmCallCount(nextLlmCallCount)
                    .mergeUsage(state, result)
                    .events(buildEvents(phaseEvent, iterStartEvent, iterEndEvent))
                    .build();
        }
    }

    /**
     * Nudge injected when the model tries to end a turn with prose while the
     * task still owes a file. It restates the contract instead of describing
     * the next step, because the model's own narration is what produced the
     * premature stop in the first place.
     */
    private static final String DELIVERABLE_PENDING_NUDGE = "\n\n"
            + "## 交付尚未完成（不要用文字结束本轮）\n\n"
            + "你上一条回复只有文字，没有发出任何工具调用，因此任务**还没有产出任何文件**。\n"
            + "请立即调用工具继续推进，**这一轮必须包含至少一个 tool_call**：\n"
            + "- 如果还没写文件 → 调用 `write_file` 写入内容；\n"
            + "- 如果文件已写好 → 调用 `render_html_deck` 渲染，或执行脚本生成最终产物；\n"
            + "- 如果产物已生成 → 调用 `send_file` 把文件发给用户。\n"
            + "禁止用「我现在就开始…」「接下来我将…」这类描述代替实际的工具调用。\n";

    /**
     * Tool names whose invocation means the agent has actually produced (or
     * is about to produce) a user-facing artifact. Used to decide whether a
     * prose-only turn is a premature stop or a legitimate final answer.
     */
    private static final Set<String> DELIVERABLE_TOOL_NAMES = Set.of(
            "write_file", "edit_file", "append_file",
            "render_html_deck", "render_html_image", "renderPptx", "renderPptxFromFile",
            "render_docx", "renderDocx", "renderDocxFromFile", "render_docx_from_files",
            "render_xlsx", "renderXlsx", "render_pdf", "renderPdf",
            "runSkillScript", "run_skill_script",
            "send_file", "sendFile",
            "image_generate", "video_generate",
            "code_execute", "codeExecute", "shell_execute", "shellExecute",
            "local_shell", "execute_shell_command");

    /**
     * Tools that produce a finished, user-facing artifact (or deliver one).
     * Unlike {@link #DELIVERABLE_TOOL_NAMES}, intermediate steps such as
     * {@code write_file}/{@code runSkillScript} are excluded: writing the first
     * chunk of an HTML deck is not a reason to accept a prose wrap-up.
     */
    private static final Set<String> TERMINAL_DELIVERY_TOOL_NAMES = Set.of(
            "send_file", "sendFile",
            "render_pptx", "render_pptx_from_file", "renderPptx", "renderPptxFromFile",
            "render_docx", "render_docx_from_files", "renderDocx", "renderDocxFromFile",
            "render_xlsx", "renderXlsx", "render_pdf", "renderPdf",
            "image_generate", "video_generate");

    /**
     * Decides whether a prose-only turn should be turned back into a tool
     * call instead of ending the run.
     *
     * <p>The guard is deliberately narrow so it cannot hijack ordinary Q&amp;A
     * agents:
     * <ol>
     *   <li>the iteration budget must still have room — otherwise the model
     *       is out of turns and re-prompting would only loop;</li>
     *   <li>the agent must actually own a deliverable-capable tool in this
     *       turn — an agent with only read/search tools has nothing to
     *       produce, so its prose answer is legitimate;</li>
     *   <li>no finished artifact has been delivered yet in the current turn —
     *       once a file was sent or a document was rendered, a prose wrap-up is
     *       a normal ending. Intermediate writes (a single HTML chunk) must not
     *       disable the guard, otherwise chunked deck building ends after the
     *       first page;</li>
     *   <li>the turn looks like narration rather than an answer: either it is
     *       very short, or it announces an action it did not perform.</li>
     * </ol>
     */
    private boolean shouldContinueForPendingDeliverable(aiworkerStateAccessor accessor,
                                                        String content,
                                                        List<ToolCallback> activeCallbacks) {
        if (accessor == null) return false;
        // (1) iteration budget
        int max = accessor.maxIterations();
        if (max <= 0 || accessor.iterationCount() >= max - 1) return false;

        // (3) has a finished artifact already been delivered in this turn?
        if (hasDeliveredArtifactThisTurn(accessor.messages())) return false;

        // (2) does this agent own a deliverable-capable tool at all?
        // Use the turn's active callbacks (after progressive disclosure) rather
        // than the static tool set, so a tool demoted from the advertised set
        // doesn't silently disable the guard.
        if (!hasDeliverableToolAvailable(activeCallbacks)) return false;

        // (4) does the turn read like narration instead of an answer?
        return looksLikeNarration(content);
    }

    /**
     * True when the current turn (messages after the newest user request) has
     * already delivered a finished artifact. Intermediate deliverable tools
     * such as write_file deliberately do not count.
     */
    private boolean hasDeliveredArtifactThisTurn(List<Message> messages) {
        if (messages == null) return false;
        for (int i = messages.size() - 1; i >= 0; i--) {
            Message m = messages.get(i);
            if (m instanceof UserMessage) return false;
            if (m instanceof AssistantMessage am && am.getToolCalls() != null) {
                for (AssistantMessage.ToolCall tc : am.getToolCalls()) {
                    String name = tc.name();
                    if (name != null && TERMINAL_DELIVERY_TOOL_NAMES.contains(name.toLowerCase(Locale.ROOT))) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    /**
     * True when the latest streaming result carries no terminal delivery tool
     * call (send_file / render_pptx / ...). Used by the PPT intent forced guard
     * so a turn that only talks about PPT without actually delivering is not
     * accepted as a final answer.
     */
    private static boolean noTerminalDeliveryToolCall(NodeStreamingChatHelper.StreamResult result) {
        if (result == null || result.toolCalls() == null || result.toolCalls().isEmpty()) {
            return true;
        }
        for (AssistantMessage.ToolCall tc : result.toolCalls()) {
            String name = tc.name() == null ? "" : tc.name().toLowerCase(Locale.ROOT);
            if (TERMINAL_DELIVERY_TOOL_NAMES.contains(name)) {
                return false;
            }
        }
        return true;
    }

    /** Case-insensitive membership test for the mixed-case tool name sets. */
    private static boolean matchesToolName(Set<String> names, String name) {
        if (name == null) return false;
        String lower = name.toLowerCase(Locale.ROOT);
        for (String candidate : names) {
            if (candidate.toLowerCase(Locale.ROOT).equals(lower)) return true;
        }
        return false;
    }

    /** True when the agent's tool set contains at least one deliverable tool. */
    private boolean hasDeliverableToolAvailable(List<ToolCallback> callbacks) {
        if (callbacks == null) return false;
        for (ToolCallback cb : callbacks) {
            if (matchesToolName(DELIVERABLE_TOOL_NAMES, cb.getToolDefinition().name())) return true;
        }
        return false;
    }

    private static String evidenceWarning(List<String> unsupportedReferences) {
        return "\n\n[证据不足] 以下引用未出现在本轮已读取/搜索到的工具证据中，或缺少有效来源标注："
                + String.join(", ", unsupportedReferences)
                + "。请继续检索/读取相关证据后再下结论。";
    }

    private AssistantMessage.ToolCall deserializeToolCall(String json) {
        try {
            @SuppressWarnings("unchecked")
            Map<String, String> map = OBJECT_MAPPER.readValue(json, Map.class);
            return new AssistantMessage.ToolCall(
                    map.getOrDefault("id", UUID.randomUUID().toString()),
                    map.getOrDefault("type", "function"),
                    map.getOrDefault("name", ""),
                    map.getOrDefault("arguments", "")
            );
        } catch (Exception e) {
            log.error("[ReasoningNode] Failed to deserialize forced_tool_call: {}", e.getMessage());
            throw new RuntimeException("无法反序列化 forced_tool_call: " + e.getMessage(), e);
        }
    }

    /**
     * Compose the per-call event list, dropping any null entries so the
     * iteration-boundary toggle ({@code aiworker.stream.iteration-events})
     * works without forcing every caller into branching code.
     */
    private static List<GraphEventPublisher.GraphEvent> buildEvents(GraphEventPublisher.GraphEvent... events) {
        List<GraphEventPublisher.GraphEvent> out = new ArrayList<>(events.length);
        for (GraphEventPublisher.GraphEvent ev : events) {
            if (ev != null) out.add(ev);
        }
        return out;
    }

    /**
     * C4: render drained environment notifications into a single markdown
     * block suitable for injection as a {@code SystemMessage} in
     * {@code nonHistoryPrefix}. Returns {@code null} for an empty list so the
     * caller can skip injection entirely (no "(empty)" noise).
     */
    // Package-private so black-box tests in com.aiworker.agent.graph.node can
    // exercise the real production rendering without duplicating the format.
    static String renderEnvironmentNotifications(
            List<com.aiworker.agent.runtime.EnvironmentNotification> notes) {
        if (notes == null || notes.isEmpty()) {
            return null;
        }
        StringBuilder sb = new StringBuilder(128);
        sb.append("## 📢 环境变更通知（本轮新增，请立即据此调整计划）\n\n");
        for (com.aiworker.agent.runtime.EnvironmentNotification n : notes) {
            sb.append("- ").append(n.message()).append('\n');
        }
        sb.append("\n以上通知由 Java 运行时检测并注入，权威可信。")
                .append("如果通知涉及你正在使用的工具/skill，请立即调整后续步骤；")
                .append("如果与当前任务无关，可忽略。");
        return sb.toString();
    }

    /**
     * Render the per-turn "skills loaded this run" hint as a short
     * SystemMessage. Kept out of the stable skill-catalog segment (which is
     * rendered with an empty loadedThisRun set for prompt-cache stability)
     * so the model still knows which skills it already pulled in via
     * load_skill without invalidating the cached system+catalog prefix.
     * Returns {@code null} for an empty set so the caller can skip
     * injection entirely.
     */
    // Package-private so tests can exercise the format without duplicating it.
    static String renderLoadedSkillsHint(java.util.Set<String> loadedThisRun) {
        if (loadedThisRun == null || loadedThisRun.isEmpty()) {
            return null;
        }
        StringBuilder sb = new StringBuilder(96);
        sb.append("Skills already loaded this run (available in context, do not re-load): ");
        sb.append(String.join(", ", loadedThisRun.stream()
                .map(n -> "`" + n + "`")
                .toList()));
        sb.append('.');
        return sb.toString();
    }

    /**
     * Build the part of the Prompt that does not depend on history messages:
     * system prompt, workspace runtime context, and (when wiring permits) the
     * wiki relevant-pages snippet. Extracted so the initial Prompt assembly
     * and the PTL retry path can share one source of truth — historically
     * these were two parallel code paths and the retry one silently dropped
     * the wiki injection.
     * <p>
     * {@code systemPrompt} is consumed as-is; the upstream callsite has
     * already appended the tool-use enforcement clause, so this helper must
     * NOT re-append it (doing so would duplicate the clause on every retry).
     *
     * @param systemPrompt      Fully-built system prompt (with tool-use
     *                          enforcement already appended upstream).
     * @param workspaceBasePath Active workspace directory; passed to
     *                          {@link RuntimeContextInjector}.
     * @param agentIdStr        Agent ID as carried in graph state — parsed
     *                          to {@code Long} only when non-empty and
     *                          numeric; otherwise the wiki segment is
     *                          skipped (matches the pre-refactor behavior).
     * @param userMsg           Current user message used by
     *                          {@code WikiContextService} to score
     *                          relevance.
     */
    // Package-private so ReasoningNodePtlPromptTest can directly assert on
    // the wiki / runtime-context layout; the production callsites inside
    // this class call it via {@code this.buildNonHistoryPrefix(...)} so
    // narrowing the visibility doesn't change behavior.
    List<Message> buildNonHistoryPrefix(String systemPrompt,
                                        String workspaceBasePath,
                                        String agentIdStr,
                                        String userMsg,
                                        com.aiworker.agent.context.ChatOrigin chatOrigin,
                                        String runtimeModelName,
                                        String runtimeProviderId) {
        List<Message> prefix = new ArrayList<>();
        prefix.add(new SystemMessage(systemPrompt));
        prefix.add(new UserMessage(RuntimeContextInjector.buildContextMessage(
                workspaceBasePath, null, chatOrigin, runtimeModelName, runtimeProviderId)));
        // When this turn already recalled the user's own current project from
        // structured memory, skip auto-injecting knowledge-base reference context.
        // Otherwise the KB pages (reference material, possibly about unrelated
        // projects) compete with — and tend to override — the user's actual
        // project identity. The agent can still query the wiki on demand.
        boolean projectRecalled = userMsg != null
                && userMsg.contains(com.aiworker.memory.service.StructuredMemoryService.PROJECT_RECALLED_MARKER);
        if (projectRecalled) {
            log.debug("[ReasoningNode] Skipping wiki-relevant injection: user's project was recalled from memory this turn");
        }
        if (!projectRecalled && wikiContextService != null && agentIdStr != null && !agentIdStr.isEmpty()) {
            try {
                Long parsedAgentId = Long.parseLong(agentIdStr);
                Integer wikiBudgetTokens = (prefixBudgetPlan != null && prefixBudgetPlan.enabled())
                        ? prefixBudgetPlan.wikiTokens() : null;
                String wikiRelevant = wikiContextService.buildRelevantContext(parsedAgentId, userMsg, wikiBudgetTokens);
                if (wikiRelevant != null && !wikiRelevant.isBlank()) {
                    prefix.add(new UserMessage(wikiRelevant));
                }
            } catch (NumberFormatException ignored) {
                // agentId not numeric — skip wiki injection (matches prior behavior).
            }
        }
        // Live team-board snapshot for leads: a UserMessage (never SystemMessage,
        // per the runtime-context cache discipline) listing in-flight tasks, so a
        // lead mid-conversation neither duplicates nor prematurely closes work.
        // buildBoardSnapshot returns null for non-leads and idle boards.
        if (teamContextBuilder != null && agentIdStr != null && !agentIdStr.isEmpty()) {
            try {
                String boardSnapshot = teamContextBuilder.buildBoardSnapshot(Long.parseLong(agentIdStr));
                if (boardSnapshot != null && !boardSnapshot.isBlank()) {
                    prefix.add(new UserMessage(boardSnapshot));
                }
            } catch (NumberFormatException ignored) {
                // agentId not numeric — skip board injection.
            }
        }
        return prefix;
    }

    private void pushPhase(String conversationId, String phase, Map<String, Object> extra) {
        if (streamTracker == null || !StringUtils.hasText(conversationId)) {
            return;
        }
        streamTracker.updatePhase(conversationId, phase);
        streamTracker.broadcastObject(conversationId, "phase", GraphEventPublisher.phase(phase, extra).data());
    }

    /**
     * Narrow the advertised tool set to the active SOP node's allowlist.
     * Null allowlist means "no SOP" or "no per-node restriction"; an empty
     * allowlist still leaves the core/SOP tools visible so the flow never
     * becomes inescapable.
     */
    private List<ToolCallback> filterBySopScope(List<ToolCallback> callbacks, String conversationId) {
        if (sopStateService == null || callbacks == null || callbacks.isEmpty()
                || conversationId == null || conversationId.isBlank()) {
            return callbacks;
        }
        Set<String> allowed;
        try {
            allowed = sopStateService.allowedToolNames(conversationId);
        } catch (Exception e) {
            log.warn("[ReasoningNode] SOP tool scope lookup failed for {}: {}",
                    conversationId, e.getMessage());
            return callbacks;
        }
        if (allowed == null) {
            return callbacks;
        }
        List<ToolCallback> filtered = new ArrayList<>();
        for (ToolCallback callback : callbacks) {
            String name = callback.getToolDefinition() != null
                    ? callback.getToolDefinition().name() : null;
            if (name == null || SOP_CORE_TOOLS.contains(name) || allowed.contains(name)) {
                filtered.add(callback);
            }
        }
        return filtered.isEmpty() ? callbacks : filtered;
    }

    /**
     * 根据 ChatModel 类型构建合适的 ChatOptions。
     * - AnthropicChatModel → AnthropicChatOptions（支持 extended thinking）
     * - 其他（OpenAI/DashScope）→ OpenAiChatOptions（支持 reasoningEffort）
     */
    private ChatOptions buildChatOptions(String effectiveReasoning, List<ToolCallback> activeCallbacks) {
        // Anthropic 协议模型（AnthropicChatModel）：MiniMax 也用此协议但不支持 thinking
        if (chatModel instanceof org.springframework.ai.anthropic.AnthropicChatModel anthropicModel) {
            org.springframework.ai.anthropic.AnthropicChatOptions.Builder builder =
                    org.springframework.ai.anthropic.AnthropicChatOptions.builder()
                    .toolCallbacks(activeCallbacks)
                    .internalToolExecutionEnabled(false);

            // 仅对真正的 Claude 模型启用 extended thinking（MiniMax 等走 Anthropic 协议但不支持）
            String thinkingLevel = ThinkingLevelHolder.get();
            boolean thinkingOn = thinkingLevel != null && !"off".equalsIgnoreCase(thinkingLevel);
            String currentModel = getAnthropicModelName(anthropicModel);
            boolean isClaudeModel = currentModel != null && currentModel.toLowerCase().contains("claude");

            if (thinkingOn && isClaudeModel) {
                int budgetTokens = switch (thinkingLevel.toLowerCase()) {
                    case "low" -> 4096;
                    case "medium" -> 8192;
                    case "high" -> 16384;
                    case "max" -> 32768;
                    default -> 16384;
                };
                builder.thinking(org.springframework.ai.anthropic.api.AnthropicApi.ThinkingType.ENABLED, budgetTokens);
                builder.maxTokens(budgetTokens + effectiveMaxOutputTokens());
                builder.temperature(1.0);
                log.info("[ReasoningNode] Anthropic extended thinking enabled: model={}, budget={}", currentModel, budgetTokens);
            } else {
                builder.maxTokens(effectiveMaxOutputTokens());
                if (thinkingOn && !isClaudeModel) {
                    log.debug("[ReasoningNode] Anthropic protocol model {} does not support thinking, skipping", currentModel);
                }
            }
            return builder.build();
        }

        // OpenAI / DashScope / 其他
        // 始终使用 OpenAiChatOptions（而非 ToolCallingChatOptions），
        // 因为 ToolCallingChatOptions 会丢失 OpenAI 特有参数（streamUsage 等），
        // 导致 Kimi 等 OpenAI 兼容 API 响应异常或提前截断。
        // DashScope rejects max_tokens above its 8192 ceiling with a 400 that
        // the failover layer misreads as "model not found"; clamp so a
        // DashScope-backed model never overflows the provider limit.
        int effectiveMaxTokens = effectiveMaxOutputTokens();
        if (chatModel instanceof com.alibaba.cloud.ai.dashscope.chat.DashScopeChatModel
                && effectiveMaxTokens > DASHSCOPE_MAX_OUTPUT_TOKENS) {
            log.debug("[ReasoningNode] Clamping max_tokens {} -> {} for DashScope-backed model",
                    effectiveMaxTokens, DASHSCOPE_MAX_OUTPUT_TOKENS);
            effectiveMaxTokens = DASHSCOPE_MAX_OUTPUT_TOKENS;
        }
        OpenAiChatOptions.Builder oaiBuilder = OpenAiChatOptions.builder()
                .toolCallbacks(activeCallbacks)
                .maxTokens(effectiveMaxTokens);
        if (StringUtils.hasText(effectiveReasoning)) {
            oaiBuilder.reasoningEffort(effectiveReasoning);
        }
        OpenAiChatOptions oaiOpts = oaiBuilder.build();
        oaiOpts.setInternalToolExecutionEnabled(false);
        oaiOpts.setStreamUsage(true);
        return oaiOpts;
    }

    /**
     * 解析有效的 reasoningEffort。
     * 优先级：ThinkingLevelHolder（请求级） > 构造时的 reasoningEffort（Agent/模型默认）。
     * "off" 会清除 reasoningEffort（返回 null）。
     *
     * <p>PR-1.2 (RFC-049 L1-B): If the bound model's family does not support
     * {@code reasoning_effort} (as declared via {@link #supportsReasoningEffort} at
     * construction time), the front-end thinking-level override is ignored.
     * Chat-type models like {@code deepseek-chat} must not be forced into thinking mode
     * just because the user ticked "deep thinking" in the UI — this is a product
     * contract, not a runtime option.
     */
    private String resolveEffectiveReasoningEffort() {
        String requestLevel = ThinkingLevelHolder.get();
        if (requestLevel != null) {
            if ("off".equalsIgnoreCase(requestLevel)) {
                return null;
            }
            if (!this.supportsReasoningEffort) {
                log.debug("[ReasoningNode] Ignoring thinkingLevel='{}' — bound model family does not support reasoning_effort",
                        requestLevel);
                return null;
            }
            // thinkingLevel → reasoningEffort 映射
            return switch (requestLevel.toLowerCase()) {
                case "low" -> "low";
                case "medium" -> "medium";
                case "high" -> "high";
                case "max" -> "high"; // OpenAI 最高支持 high
                default -> requestLevel; // 透传未知值
            };
        }
        // 无请求级覆盖，使用构造时的默认值
        return this.reasoningEffort;
    }

    /**
     * 从 AnthropicChatModel 的 defaultOptions 中提取模型名称。
     * 用于判断是否为真正的 Claude 模型（vs MiniMax 等走 Anthropic 协议的非 Claude 模型）。
     */
    private String getAnthropicModelName(org.springframework.ai.anthropic.AnthropicChatModel model) {
        try {
            var options = model.getDefaultOptions();
            if (options instanceof org.springframework.ai.anthropic.AnthropicChatOptions aOpts) {
                return aOpts.getModel();
            }
        } catch (Exception e) {
            log.debug("[ReasoningNode] Failed to extract Anthropic model name: {}", e.getMessage());
        }
        return null;
    }

    /**
     * Rebuild {@code options} with a higher max-tokens budget for a
     * max_tokens-truncation continuation. Doubles the current cap, bounded by
     * {@link #MAX_OUTPUT_CONTINUATION_HARD_CAP}.

     * <p>Returns {@code null} when the options are not rebuildable (non-OpenAI
     * chat models) — the caller then skips continuation and degrades to
     * INCOMPLETE.
     */
    private ChatOptions withIncreasedMaxTokens(ChatOptions options) {
        if (!(options instanceof OpenAiChatOptions oai)) {
            return null;
        }
        int current = oai.getMaxTokens() != null ? oai.getMaxTokens() : 0;
        if (current <= 0) {
            current = DEFAULT_MAX_OUTPUT_TOKENS;
        }
        int boosted = Math.min(Math.max(1, current * 2), MAX_OUTPUT_CONTINUATION_HARD_CAP);
        OpenAiChatOptions rebuilt = OpenAiChatOptions.fromOptions(oai);
        rebuilt.setMaxTokens(boosted);
        log.debug("[ReasoningNode] Boosting maxTokens {} -> {} for output continuation", current, boosted);
        return rebuilt;
    }

    /**
     * Emit the result after a successful max_tokens continuation. A tool-call
     * turn hands control to the normal tool-execution branch (the agent chose to
     * call a tool mid-continuation); otherwise the completed text becomes the
     * final answer. {@code accumulated} carries the pre-continuation text when a
     * truncated segment was kept; the continuation's own text is the tail.
     */
    private Map<String, Object> emitContinuationResolved(
            NodeStreamingChatHelper.StreamResult result,
            String accumulated, String accumulatedThinking,
            int nextLlmCallCount, String conversationId,
            OverAllState state, aiworkerStateAccessor accessor,
            GraphEventPublisher.GraphEvent phaseEvent,
            GraphEventPublisher.GraphEvent iterStartEvent) {
        if (result.hasToolCalls()) {
            pushPhase(conversationId, "executing_tool", Map.of(
                    "iteration", accessor.iterationCount(),
                    "toolCount", result.toolCalls().size()
            ));
            return reasonOutput()
                    .needsToolCall(true)
                    .shouldSummarize(false)
                    .toolCalls(result.toolCalls())
                    .messages(List.of((Message) result.assistantMessage()))
                    .currentPhase("reasoning")
                    .currentThinking(result.thinking())
                    .streamedContent(result.text() != null ? result.text() : "")
                    .streamedThinking(result.thinking())
                    .contentStreamed(true)
                    .thinkingStreamed(!result.thinking().isEmpty())
                    .llmCallCount(nextLlmCallCount)
                    .mergeUsage(state, result)
                    .build();
        }
        String tail = result.text() != null ? result.text() : "";
        String completed = tail;
        if (accumulated != null && !accumulated.isBlank()
                && tail.startsWith(accumulated.substring(Math.max(0, accumulated.length() - 120)))) {
            // The continuation re-echoed the tail of the truncated text; avoid
            // doubling it in the final answer.
            completed = tail;
        } else if (accumulated != null && !accumulated.isBlank()) {
            completed = accumulated + tail;
        }
        String thinking = (result.thinking() != null && !result.thinking().isBlank())
                ? result.thinking()
                : accumulatedThinking;
        log.info("[ReasoningNode] Continuation final answer assembled ({} chars)", completed.length());
        return reasonOutput()
                .needsToolCall(false)
                .shouldSummarize(false)
                .finalAnswer(completed)
                .finalThinking(thinking)
                .thinkingStreamed(!thinking.isBlank())
                .contentStreamed(true)
                .llmCallCount(nextLlmCallCount)
                .mergeUsage(state, result)
                .events(buildEvents(phaseEvent, iterStartEvent))
                .finishReason(FinishReason.NORMAL)
                .build();
    }
}
