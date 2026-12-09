package com.ticket.agent.application;

import com.ticket.agent.domain.model.KnowledgeChunk;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 引用溯源单测：去重、最多 3 条、固定格式、无来源时不追加任何内容。
 */
class CitationFormatterTest {

    @Test
    @DisplayName("来源列表：同标题同来源去重，最多 3 条")
    void shouldDeduplicateAndLimitSources() {
        List<KnowledgeChunk> chunks = List.of(
                chunk("退票时间与手续费", "refund-rules.md"),
                chunk("退票时间与手续费", "refund-rules.md"),
                chunk("退款到账时间", "refund-rules.md"),
                chunk("发票", "ticketing-rules.md"),
                chunk("购票流程", "ticketing-rules.md"));

        List<String> sources = CitationFormatter.sources(chunks);

        assertThat(sources).hasSize(3);
        assertThat(sources.get(0)).isEqualTo("退票时间与手续费（refund-rules.md）");
        assertThat(sources.get(1)).isEqualTo("退款到账时间（refund-rules.md）");
        assertThat(sources.get(2)).isEqualTo("发票（ticketing-rules.md）");
    }

    @Test
    @DisplayName("引用块格式固定为「参考来源：\\n- 标题（来源）」")
    void shouldFormatCitationBlock() {
        String block = CitationFormatter.citationBlock(List.of(chunk("退票时间与手续费", "refund-rules.md")));

        assertThat(block).isEqualTo("\n\n参考来源：\n- 退票时间与手续费（refund-rules.md）");
    }

    @Test
    @DisplayName("追加来源：答案原文保持在前，引用块在后")
    void shouldAppendSourcesAfterAnswer() {
        String answer = CitationFormatter.appendSources("距开演 7 天以上退票不收手续费。",
                List.of(chunk("退票时间与手续费", "refund-rules.md")));

        assertThat(answer).startsWith("距开演 7 天以上退票不收手续费。");
        assertThat(answer).contains("参考来源：");
        assertThat(answer).contains("- 退票时间与手续费（refund-rules.md）");
    }

    @Test
    @DisplayName("无来源：不追加任何内容，答案原样返回")
    void shouldNotAppendWhenNoChunks() {
        assertThat(CitationFormatter.citationBlock(List.of())).isEmpty();
        assertThat(CitationFormatter.citationBlock(null)).isEmpty();
        assertThat(CitationFormatter.appendSources("回答", List.of())).isEqualTo("回答");
        assertThat(CitationFormatter.appendSources(null, null)).isEmpty();
    }

    private KnowledgeChunk chunk(String title, String source) {
        return new KnowledgeChunk(title, "内容", "", source);
    }
}
