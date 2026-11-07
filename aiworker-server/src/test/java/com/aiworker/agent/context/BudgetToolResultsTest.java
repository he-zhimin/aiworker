package com.aiworker.agent.context;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import com.aiworker.agent.graph.executor.ToolResultStorage;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Pins {@link ConversationWindowManager#budgetToolResultsForModelInput} — the
 * P1-3 budget pass that folds the oldest over-budget tool results into
 * placeholders while keeping the newest K verbatim.
 */
class BudgetToolResultsTest {

    private static final ConversationWindowManager MANAGER = new ConversationWindowManager(
            null, null, null);

    private static ToolResponseMessage toolResp(String id, String name, String body) {
        return ToolResponseMessage.builder()
                .responses(List.of(new ToolResponseMessage.ToolResponse(id, name, body)))
                .build();
    }

    private static String bodyOf(Message m) {
        return ((ToolResponseMessage) m).getResponses().get(0).responseData();
    }

    @Test
    @DisplayName("非正预算 / 空消息是 no-op（返回同一引用）")
    void nonPositiveBudgetIsNoop() {
        List<Message> in = List.of(toolResp("t1", "search", "x".repeat(500)));
        List<Message> empty = List.of();
        assertSame(in, MANAGER.budgetToolResultsForModelInput(in, 0, 3));
        assertSame(in, MANAGER.budgetToolResultsForModelInput(in, -1, 3));
        assertSame(empty, MANAGER.budgetToolResultsForModelInput(empty, 1000, 3));
        assertSame(null, MANAGER.budgetToolResultsForModelInput(null, 1000, 3));
    }

    @Test
    @DisplayName("总预算内全部保留原样")
    void withinBudgetKeepsAll() {
        List<Message> in = new ArrayList<>();
        in.add(toolResp("c0", "search", "a".repeat(100)));
        in.add(toolResp("c1", "search", "b".repeat(100)));

        List<Message> out = MANAGER.budgetToolResultsForModelInput(in, 10_000, 1);

        assertSame(in, out);
        assertTrue(bodyOf(out.get(0)).startsWith("a"));
    }

    @Test
    @DisplayName("超预算时折叠最旧的结果，最新 K 条保持完整")
    void overBudgetFoldsOldestKeepsNewestK() {
        String big = "x".repeat(2_000);
        List<Message> in = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            in.add(toolResp("call-" + i, "search", "result-" + i + " " + big));
        }

        // Budget fits ~2 entries; keep newest 2 verbatim, fold the older 3.
        List<Message> out = MANAGER.budgetToolResultsForModelInput(in, 4_500, 2);

        // Newest two untouched.
        assertTrue(bodyOf(out.get(4)).contains("result-4"));
        assertTrue(bodyOf(out.get(3)).contains("result-3"));
        // Oldest folded into placeholder.
        assertTrue(bodyOf(out.get(0)).startsWith("[Old tool output cleared"));
        assertTrue(bodyOf(out.get(1)).startsWith("[Old tool output cleared"));
        assertTrue(bodyOf(out.get(2)).startsWith("[Old tool output cleared"));
    }

    @Test
    @DisplayName("豁免工具（子代理委派）不被折叠，即使超预算")
    void exemptToolsNeverFolded() {
        String big = "y".repeat(3_000);
        List<Message> in = new ArrayList<>();
        // keep=1: newest (delegateToAgent) verbatim + exempt; older search folds.
        in.add(toolResp("c0", "search", big));
        in.add(toolResp("c1", "delegateToAgent", big));

        List<Message> out = MANAGER.budgetToolResultsForModelInput(in, 1_000, 1);

        assertTrue(bodyOf(out.get(1)).startsWith("y"),
                "exempt delegation transcript must survive the budget pass");
        assertTrue(bodyOf(out.get(0)).startsWith("[Old tool output cleared"));
    }

    @Test
    @DisplayName("spill 标记的旧结果折叠后保留路径，便于 read_file 恢复")
    void spillMarkerKeepsPathInPlaceholder() {
        String spill = ToolResultStorage.SPILL_MARKER_PREFIX
                + " tool=search full_chars=9999 path=/tmp/spill/x.txt\n"
                + "<preview>" + "p".repeat(1_500) + "</preview>";
        List<Message> in = new ArrayList<>();
        in.add(toolResp("c0", "search", spill));
        in.add(toolResp("c1", "search", "z".repeat(2_000)));

        List<Message> out = MANAGER.budgetToolResultsForModelInput(in, 500, 1);

        String folded = bodyOf(out.get(0));
        assertTrue(folded.startsWith("[Old tool output cleared"));
        assertTrue(folded.contains("/tmp/spill/x.txt"),
                "spill path must remain recoverable after folding");
    }

    @Test
    @DisplayName("本身已比占位符短的结果不折叠（避免反而变长）")
    void shortBodyNotInflated() {
        List<Message> in = new ArrayList<>();
        in.add(toolResp("c0", "search", "ok"));
        in.add(toolResp("c1", "search", "w".repeat(2_000)));

        List<Message> out = MANAGER.budgetToolResultsForModelInput(in, 100, 1);

        assertEquals("ok", bodyOf(out.get(0)));
    }
}