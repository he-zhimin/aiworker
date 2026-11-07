package com.aiworker.common.dag;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * DependencyDigestBuilder 单元测试。
 *
 * <p>验证统一的"上游依赖产物摘要"序列化：有内容才渲染、条目/总长有界、格式稳定
 * （plan-execute 与 team-board 两侧共用同一输出形状）。
 */
class DependencyDigestBuilderTest {

    private final DependencyDigestBuilder.UpstreamEntry entry(int pos, String title,
                                                             String status, String payload) {
        return new DependencyDigestBuilder.UpstreamEntry(pos, title, status, payload);
    }

    @Test
    @DisplayName("空列表返回空字符串")
    void emptyListReturnsEmpty() {
        assertEquals("", DependencyDigestBuilder.build("header", List.of()));
        assertEquals("", DependencyDigestBuilder.build("header", null));
    }

    @Test
    @DisplayName("无任何有内容条目时返回空字符串")
    void entriesWithoutContentReturnEmpty() {
        List<DependencyDigestBuilder.UpstreamEntry> entries = List.of(
                entry(1, "step one", "completed", null),
                entry(2, "step two", "pending", "  "));
        assertEquals("", DependencyDigestBuilder.build("header", entries));
    }

    @Test
    @DisplayName("有内容条目渲染 header、位置、标题、状态与载荷")
    void rendersHeaderAndFields() {
        List<DependencyDigestBuilder.UpstreamEntry> entries = List.of(
                entry(1, "step one", "completed", "{\"file\":\"a.jar\"}"));
        String digest = DependencyDigestBuilder.build("上游产物：", entries);

        assertTrue(digest.startsWith("上游产物：\n"));
        assertTrue(digest.contains("#1"));
        assertTrue(digest.contains("\"step one\""));
        assertTrue(digest.contains("[completed]"));
        assertTrue(digest.contains("\"file\""));
    }

    @Test
    @DisplayName("载荷超长被截断到 MAX_ENTRY_CHARS")
    void longPayloadTruncated() {
        String huge = "x".repeat(DependencyDigestBuilder.MAX_ENTRY_CHARS + 100);
        String digest = DependencyDigestBuilder.build("h",
                List.of(entry(1, "t", "done", huge)));

        assertTrue(digest.contains("…"));
        assertTrue(digest.length() < DependencyDigestBuilder.MAX_ENTRY_CHARS + 150);
    }

    @Test
    @DisplayName("条目数超 MAX_ENTRIES 时输出省略行")
    void tooManyEntriesTruncated() {
        List<DependencyDigestBuilder.UpstreamEntry> entries =
                java.util.stream.IntStream.rangeClosed(1, 10)
                        .mapToObj(i -> entry(i, "step " + i, "done", "payload-" + i))
                        .toList();
        String digest = DependencyDigestBuilder.build("h", entries);

        assertTrue(digest.contains("…（更多上游产物省略）"));
        // 渲染 MAX_ENTRIES 条 + 省略行
        long rendered = digest.lines()
                .filter(l -> l.startsWith("· #"))
                .count();
        assertEquals(DependencyDigestBuilder.MAX_ENTRIES, rendered);
        assertFalse(digest.contains("payload-7"));
    }

    @Test
    @DisplayName("header 仅在首个有内容条目出现一次")
    void headerWrittenOnce() {
        List<DependencyDigestBuilder.UpstreamEntry> entries = List.of(
                entry(1, "a", "done", "x"),
                entry(2, "b", "done", "y"));
        String digest = DependencyDigestBuilder.build("HEAD", entries);

        long headerCount = digest.lines().filter(l -> l.equals("HEAD")).count();
        assertEquals(1, headerCount);
    }
}