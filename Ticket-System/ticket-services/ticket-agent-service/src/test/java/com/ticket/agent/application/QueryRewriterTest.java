package com.ticket.agent.application;

import com.ticket.agent.domain.model.ChatMessage;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 查询改写单测：短问题拼接、指代词、无历史、长问题不变、停用词过滤、结果长度上限。
 */
class QueryRewriterTest {

    private final QueryRewriter rewriter = new QueryRewriter();

    @Test
    @DisplayName("过短问题：拼接上一轮用户问题里的实词")
    void shouldExpandShortQuestionWithPreviousKeywords() {
        List<ChatMessage> history = List.of(user("退票手续费怎么算的"), assistant("距开演 7 天以上不收手续费。"));

        String rewritten = rewriter.rewrite("多少钱", history);

        assertThat(rewritten).startsWith("多少钱");
        assertThat(rewritten).contains("退票手续费");
        assertThat(rewritten).doesNotContain("怎么");
    }

    @Test
    @DisplayName("指代词：即使当前问题不短，也补上一轮上下文")
    void shouldExpandWhenReferenceWordPresent() {
        List<ChatMessage> history = List.of(user("退票手续费怎么收取"));

        String rewritten = rewriter.rewrite("这个规则具体是怎么算的", history);

        assertThat(rewritten).startsWith("这个规则具体是怎么算的");
        assertThat(rewritten).contains("退票手续费");
        assertThat(rewritten).contains("收取");
    }

    @Test
    @DisplayName("无历史：原样返回（只做 trim）")
    void shouldReturnOriginalWhenHistoryEmpty() {
        assertThat(rewriter.rewrite("多少钱", List.of())).isEqualTo("多少钱");
        assertThat(rewriter.rewrite("  多少钱  ", null)).isEqualTo("多少钱");
    }

    @Test
    @DisplayName("长问题且无指代：原样返回，不做改写")
    void shouldKeepLongQuestionUnchanged() {
        String question = "请问演出取消之后退款多久能到账";

        assertThat(rewriter.rewrite(question, List.of(user("退票规则是什么")))).isEqualTo(question);
    }

    @Test
    @DisplayName("停用词：疑问词/语气词/指代词不进入改写关键词")
    void shouldDropStopWords() {
        List<ChatMessage> history = List.of(user("这个退票手续费怎么收的？"));

        String rewritten = rewriter.rewrite("多少钱", history);

        assertThat(rewritten).contains("退票手续费");
        assertThat(rewritten).doesNotContain("这个");
        assertThat(rewritten).doesNotContain("怎么");
        assertThat(rewritten).doesNotContain("？");
    }

    @Test
    @DisplayName("结果长度上限：最多 60 字")
    void shouldCapRewrittenLength() {
        List<ChatMessage> history = List.of(user(
                "退票手续费 refund 儿童票 学生票 发票 改签 转赠 电子票 纸质票 限购 余票 支付 订单 实名 证件"));

        String rewritten = rewriter.rewrite("还有呢", history);

        assertThat(rewritten.length()).isLessThanOrEqualTo(60);
    }

    @Test
    @DisplayName("去重：当前问题里已有的词不再重复拼接")
    void shouldNotDuplicateKeywordAlreadyInCurrentQuestion() {
        List<ChatMessage> history = List.of(user("退票手续费怎么算"));

        String rewritten = rewriter.rewrite("退票手续费呢", history);

        assertThat(rewritten.chars().filter(ch -> ch == '退').count()).isEqualTo(1);
    }

    @Test
    @DisplayName("历史里只有 assistant 消息：没有可用的上一轮用户问题，原样返回")
    void shouldIgnoreHistoryWithoutUserMessage() {
        List<ChatMessage> history = List.of(assistant("可以退票，请提供订单号。"));

        assertThat(rewriter.rewrite("多少钱", history)).isEqualTo("多少钱");
    }

    @Test
    @DisplayName("空问题：返回空串，不抛异常")
    void shouldHandleBlankQuestion() {
        assertThat(rewriter.rewrite("", List.of(user("退票规则")))).isEmpty();
        assertThat(rewriter.rewrite(null, List.of(user("退票规则")))).isEmpty();
        assertThat(rewriter.rewrite("   ", List.of(user("退票规则")))).isEmpty();
    }

    private ChatMessage user(String content) {
        return new ChatMessage(1L, "chat-1", "user", content, 0, null);
    }

    private ChatMessage assistant(String content) {
        return new ChatMessage(2L, "chat-1", "assistant", content, 0, null);
    }
}
