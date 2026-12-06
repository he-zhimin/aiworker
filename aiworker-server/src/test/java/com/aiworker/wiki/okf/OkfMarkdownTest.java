package com.aiworker.wiki.okf;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class OkfMarkdownTest {

    @Test
    @DisplayName("parses frontmatter, type, title and aliases")
    void parsesFrontmatter() {
        String md = """
                ---
                type: Playbook
                title: 订单取消
                description: 取消已创建订单
                aliases: [取消订单, 撤单]
                ---

                # Summary

                正文
                """;

        OkfMarkdown.Parsed parsed = OkfMarkdown.parse("playbooks/order-cancel", md);

        assertThat(parsed.conceptId()).isEqualTo("playbooks/order-cancel");
        assertThat(parsed.type()).isEqualTo("Playbook");
        assertThat(parsed.title()).isEqualTo("订单取消");
        assertThat(parsed.description()).isEqualTo("取消已创建订单");
        assertThat(parsed.stringList("aliases")).containsExactly("取消订单", "撤单");
        assertThat(parsed.body()).contains("正文");
    }

    @Test
    @DisplayName("renders and round-trips a frontmatter block")
    void rendersRoundTrip() {
        String rendered = OkfMarkdown.render(Map.of(
                "type", "Topic",
                "title", "概念 A",
                "tags", List.of("wiki", "concept")), "# Summary\n\n内容");

        assertThat(rendered).startsWith("---\n");
        OkfMarkdown.Parsed parsed = OkfMarkdown.parse("topics/a", rendered);
        assertThat(parsed.type()).isEqualTo("Topic");
        assertThat(parsed.title()).isEqualTo("概念 A");
        assertThat(parsed.body()).contains("内容");
    }

    @Test
    @DisplayName("extracts citations only from the citations section")
    void extractsCitations() {
        String body = """
                # Content

                见 [别的链接](topics/other.md)

                # Citations

                [1] [原文](aiworker://wiki/raw/1)
                [2] [附件](aiworker://wiki/raw/2)
                """;

        assertThat(OkfMarkdown.citations(body))
                .containsExactly("aiworker://wiki/raw/1", "aiworker://wiki/raw/2");
    }

    @Test
    @DisplayName("normalises concept ids and keeps CJK")
    void normalisesConceptId() {
        assertThat(OkfMarkdown.normalizeConceptId("/Topics/订单 取消.md"))
                .isEqualTo("topics/订单-取消");
        assertThat(OkfMarkdown.slugOf("playbooks/order-cancel")).isEqualTo("order-cancel");
    }
}