package com.aiworker.agent.graph.node;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.messages.UserMessage;
import com.aiworker.agent.graph.NodeStreamingChatHelper.ErrorType;
import com.aiworker.agent.graph.NodeStreamingChatHelper.StreamResult;
import com.aiworker.agent.graph.node.ReasoningNode.ContinuationIntent;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Pins {@link ReasoningNode#classifyContinuation} and
 * {@link ReasoningNode#lastTurnIsToolResponse} — the logic that decides whether
 * a no-tool-call turn is a real final answer or an empty/thinking-only stop that
 * must be nudged to continue. The headline case: an interleaved-thinking model
 * that returns reasoning but no content after a successful tool call (e.g. a
 * send-file tool succeeds but the download URL is never written) must be
 * re-prompted in-run, not accepted as a final empty answer.
 */
class ReasoningNodeContinuationIntentTest {

    private static StreamResult turn(String text, String thinking, boolean hasToolCalls) {
        return new StreamResult(text, thinking, null, List.of(), hasToolCalls, 0, 0);
    }

    @Test
    @DisplayName("Visible content → FINAL (real answer).")
    void contentIsFinal() {
        assertEquals(ContinuationIntent.FINAL, ReasoningNode.classifyContinuation(turn("here it is", "", false)));
        // Content present even alongside thinking is still a real answer.
        assertEquals(ContinuationIntent.FINAL,
                ReasoningNode.classifyContinuation(turn("here it is", "let me reason", false)));
    }

    @Test
    @DisplayName("Promise-only text with no tool call → NARRATION (nudge for the real call).")
    void narrationNeedsNudge() {
        assertEquals(ContinuationIntent.NARRATION, ReasoningNode.classifyContinuation(
                turn("开始分片写 HTML，第一片包含页头与前 2 页：", "", false)));
        assertEquals(ContinuationIntent.NARRATION, ReasoningNode.classifyContinuation(
                turn("接下来我会调用 write_file 创建文件。", "", false)));
        assertEquals(ContinuationIntent.NARRATION, ReasoningNode.classifyContinuation(
                turn("好的，我这就生成 PPT。", "", false)));
        // 没有冒号/预告词、只是在描述"准备怎么改"的修正计划，同样不能当最终答案。
        String pendingEdit = "第 4–10 页的 40px 页面标题都存在两行需要 ~98px 而我只给了 72px 的问题。"
                + "统一把页面标题改为 height:104/line-height:52，并相应调整各页后续元素位置，重写全文。";
        assertTrue(ReasoningNode.looksLikeNarration(pendingEdit));
        assertEquals(ContinuationIntent.NARRATION,
                ReasoningNode.classifyContinuation(turn(pendingEdit, "", false)));
        assertTrue(ReasoningNode.looksLikeNarration("现在开始写第 1 页…"));
        // 线上原样：读完 html-contract.md 与 report.html 后，模型回了一句"规划"就结束回合，
        // 用户在微信里只看到这半句话，PPTX 永远没有产出。
        String plannedThenStop = "合同与示例已读入。接下来按「封面 → 结论开场 → 表格 → 双栏对照 → 指标条 → 时间线 → 结论开场 → 结语」"
                + "共 8 页规划，底色交替，分片写入 HTML。";
        assertTrue(ReasoningNode.looksLikeNarration(plannedThenStop));
        assertEquals(ContinuationIntent.NARRATION,
                ReasoningNode.classifyContinuation(turn(plannedThenStop, "", false)));
    }

    @Test
    @DisplayName("Renderer-rejected decks: '仍需拉高/overwrite 全文并重新渲染' is a plan, not an answer.")
    void overflowFixPlanNeedsNudge() {
        // 线上原样：render_html_deck 报文字溢出后，模型只回了一句修正计划就结束了回合，
        // 用户最终拿不到 PPTX。
        String stillOverflow = "仍溢出：渲染器按 64px 字号每行约 210px 计算，两行需 ≥428px。"
                + "封面空间有限，需把主标题提前并压缩后续元素间距。"
                + "再次 overwrite 全文，只调 P1 封面布局（主标题 top 86/height 440，其余相应上移），其余 9 页不变。";
        assertTrue(ReasoningNode.looksLikeNarration(stillOverflow));
        assertEquals(ContinuationIntent.NARRATION,
                ReasoningNode.classifyContinuation(turn(stillOverflow, "", false)));

        String pendingHeight = "P1 封面主标题框仍需拉高至 ≥428px，其余元素相应上移；P10 已修正。"
                + "直接 overwrite 全文并重新渲染。";
        assertTrue(ReasoningNode.looksLikeNarration(pendingHeight));
        assertEquals(ContinuationIntent.NARRATION,
                ReasoningNode.classifyContinuation(turn(pendingHeight, "", false)));
    }

    @Test
    @DisplayName("Delivered answers and long content must stay FINAL, not NARRATION.")
    void deliveredOrLongContentIsFinal() {
        // 只有带真实下载链接的，才视为已交付并按最终答案处理。
        assertEquals(ContinuationIntent.FINAL, ReasoningNode.classifyContinuation(
                turn("已生成 report.pptx，下载：https://example.com/a", "", false)));
        // 无链接的单纯中文完成声明不再豁免，视为未执行的预告，nudging 模型发真文件。
        assertEquals(ContinuationIntent.NARRATION, ReasoningNode.classifyContinuation(
                turn("已生成 report.pptx：共 12 页", "", false)));
        String longAnswer = "结论如下。" + "这是一段很长的正文，用来模拟正常的长答复。".repeat(40);
        assertEquals(ContinuationIntent.FINAL,
                ReasoningNode.classifyContinuation(turn(longAnswer, "", false)));
        assertFalse(ReasoningNode.looksLikeNarration(null));
        assertFalse(ReasoningNode.looksLikeNarration("   "));
    }

    @Test
    @DisplayName("Long narration plan (>400 chars) must be NARRATION, not FINAL.")
    void longNarrationPlanNeedsNudge() {
        // 线上原样：模型输出一段超过 400 字的 PPT 生成计划，旧逻辑因长度截断而
        // 直接放行当最终答案，用户在微信里只看到半句话，PPTX 永远没有产出。
        String longPlan = "我先按 html-contract.md 规划每一页的版式与结论句：封面用极浅蓝渐变 + 2 行超大标题，"
                + "结论开场用眉标 + 一句判断 + 3 条编号要点，指标条用 3–4 组 Georgia 超大数字 + 一行标签，"
                + "表格用无竖线隔行底色，双栏对照左右分栏中间 1px 竖线，结语用浅蓝渐变底 + 一句判断 + 3 条行动项。"
                + "全篇 8 页，底色白 / 雾灰 / 淡蓝交替，禁止连续 3 页同底色，每页 ≥26px 视觉焦点，"
                + "留白不少于 15%。然后分片调用 write_file 写入 decks/quarterly-report/report.html，"
                + "每片 1–2 页，随后调用 render_html_deck 渲染 manifest 与截图，再用 build_html_deck.py"
                + "构建原生可编辑 PPTX，最后调用 send_file 把 PPTX 发给用户。这是一个很长的计划，"
                + "故意超过 400 字，旧逻辑会因长度截断而漏判，直接把它当成最终答案结束回合。";
        assertTrue(longPlan.length() > 400, "fixture must exceed 400 chars");
        assertTrue(ReasoningNode.looksLikeNarration(longPlan));
        assertEquals(ContinuationIntent.NARRATION,
                ReasoningNode.classifyContinuation(turn(longPlan, "", false)));
    }

    @Test
    @DisplayName("Hallucinated delivery without evidence must be NARRATION, not FINAL.")
    void hallucinatedDeliveryNeedsNudge() {
        // 无链接、无 send_file、无 .pptx 文件名的中文完成声明不再豁免。
        assertTrue(ReasoningNode.looksLikeNarration("已生成 PPT，请查收。"));
        assertTrue(ReasoningNode.looksLikeNarration("PPT 已经完成了，你可以下载使用。"));
        assertEquals(ContinuationIntent.NARRATION,
                ReasoningNode.classifyContinuation(turn("已生成 PPT，请查收。", "", false)));
        assertEquals(ContinuationIntent.NARRATION,
                ReasoningNode.classifyContinuation(turn("PPT 已经完成了，你可以下载使用。", "", false)));
        // 有真实链接才算已交付；只有工具名/文件名的文本提及（send_file）不算豁免。
        assertFalse(ReasoningNode.looksLikeNarration("已生成 report.pptx，下载：https://example.com/a"));
        assertTrue(ReasoningNode.looksLikeNarration("PPT 文件已保存，通过 send_file 发送给用户。"));
        assertEquals(ContinuationIntent.FINAL,
                ReasoningNode.classifyContinuation(turn("已生成 report.pptx，下载：https://example.com/a", "", false)));
    }

    @Test
    @DisplayName("PPT intent with no terminal delivery tool call → NARRATION; with send_file → FINAL.")
    void pptIntentNoDeliveryNeedsNudge() {
        // 内容里提 PPT 但没有任何 tool call，且无交付证据 → NARRATION，nudging 模型去调工具。
        String pptOnly = "我已经完成了 PPT 的版式规划，接下来会生成 PPT。";
        assertEquals(ContinuationIntent.NARRATION,
                ReasoningNode.classifyContinuation(turn(pptOnly, "", false)));
        // 真正发出 send_file tool call → FINAL（不误伤真交付）。
        AssistantMessage.ToolCall sendFile = new AssistantMessage.ToolCall("id1", "function",
                "send_file", "{\"filePath\":\"decks/q/report.pptx\"}");
        AssistantMessage msg = AssistantMessage.builder()
                .content("PPT 已生成，请查收。")
                .toolCalls(List.of(sendFile))
                .build();
        StreamResult withSendFile = new StreamResult("PPT 已生成，请查收。", "", msg,
                List.of(sendFile), true, 0, 0);
        assertEquals(ContinuationIntent.FINAL,
                ReasoningNode.classifyContinuation(withSendFile));
    }

    @Test
    @DisplayName("Tool call → FINAL (owned by the tool-call branch, not the nudge loop).")
    void toolCallIsFinal() {
        assertEquals(ContinuationIntent.FINAL, ReasoningNode.classifyContinuation(turn("", "", true)));
    }

    @Test
    @DisplayName("Reasoning but no content and no tool call → THINKING_ONLY (nudge to answer).")
    void thinkingOnlyNeedsNudge() {
        assertEquals(ContinuationIntent.THINKING_ONLY,
                ReasoningNode.classifyContinuation(turn("", "I have the file, the task is done", false)));
        assertEquals(ContinuationIntent.THINKING_ONLY,
                ReasoningNode.classifyContinuation(turn("   ", "reasoning here", false)));
    }

    @Test
    @DisplayName("No content, no thinking, no tool call → BLANK (nudge to continue).")
    void blankNeedsNudge() {
        assertEquals(ContinuationIntent.BLANK, ReasoningNode.classifyContinuation(turn("", "", false)));
        assertEquals(ContinuationIntent.BLANK, ReasoningNode.classifyContinuation(turn(null, null, false)));
    }

    @Test
    @DisplayName("null / fatal / prompt-too-long / partial → FINAL (handled by other branches).")
    void otherStatesAreFinal() {
        assertEquals(ContinuationIntent.FINAL, ReasoningNode.classifyContinuation(null));

        StreamResult fatal = new StreamResult("", "", null, List.of(), false, 0, 0,
                false, "upstream boom", ErrorType.SERVER_ERROR);
        assertEquals(ContinuationIntent.FINAL, ReasoningNode.classifyContinuation(fatal));

        StreamResult promptTooLong = new StreamResult("", "", null, List.of(), false, 0, 0,
                false, null, ErrorType.PROMPT_TOO_LONG);
        assertEquals(ContinuationIntent.FINAL, ReasoningNode.classifyContinuation(promptTooLong));

        StreamResult partial = new StreamResult("", "", null, List.of(), false, 0, 0,
                true, null, ErrorType.NONE);
        assertEquals(ContinuationIntent.FINAL, ReasoningNode.classifyContinuation(partial));
    }

    @Test
    @DisplayName("isEmptyCompletion stays true only for BLANK (backward compatible).")
    void isEmptyCompletionIsBlankOnly() {
        assertTrue(ReasoningNode.isEmptyCompletion(turn("", "", false)));
        assertFalse(ReasoningNode.isEmptyCompletion(turn("", "thinking", false)));
        assertFalse(ReasoningNode.isEmptyCompletion(turn("answer", "", false)));
        assertFalse(ReasoningNode.isEmptyCompletion(turn("", "", true)));
    }

    @Test
    @DisplayName("Newest turn being a tool response is detected → picks the answer-anchored nudge.")
    void detectsTrailingToolResponse() {
        List<Message> afterTool = List.of(
                new UserMessage("send me the file"),
                new AssistantMessage("calling send_file"),
                ToolResponseMessage.builder().responses(List.of(
                        new ToolResponseMessage.ToolResponse("1", "send_file", "{\"url\":\"https://x/y\"}")))
                        .build());
        assertTrue(ReasoningNode.lastTurnIsToolResponse(afterTool));
    }

    @Test
    @DisplayName("A user/assistant turn after the tool result → not a tool-anchored stop.")
    void noTrailingToolResponse() {
        assertFalse(ReasoningNode.lastTurnIsToolResponse(List.of(
                new UserMessage("hello"))));
        assertFalse(ReasoningNode.lastTurnIsToolResponse(List.of(
                ToolResponseMessage.builder().responses(List.of(
                        new ToolResponseMessage.ToolResponse("1", "send_file", "ok"))).build(),
                new UserMessage("follow up"))));
        assertFalse(ReasoningNode.lastTurnIsToolResponse(List.of()));
        assertFalse(ReasoningNode.lastTurnIsToolResponse(null));
    }
}
