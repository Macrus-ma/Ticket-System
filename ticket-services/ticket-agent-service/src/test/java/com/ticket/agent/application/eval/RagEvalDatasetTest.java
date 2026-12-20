package com.ticket.agent.application.eval;

import com.ticket.agent.domain.model.KnowledgeChunk;
import com.ticket.agent.infrastructure.rag.KnowledgeBase;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Locale;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 评测集数据质量单测：防止后续有人随手改题、加题时把“期望关键词”写成知识库里根本不存在的词。
 * 不跑检索，只校验题面纪律——关键词必须能在对应知识文件的片段里找到，
 * 否则评测报告失真（Recall 永远为 0 却看不出是数据问题）。
 */
class RagEvalDatasetTest {

    private static final Set<String> KNOWLEDGE_SOURCES = Set.of("refund-rules.md", "ticketing-rules.md");

    private static List<KnowledgeChunk> chunks;

    @BeforeAll
    static void loadKnowledge() {
        KnowledgeBase knowledgeBase = new KnowledgeBase();
        knowledgeBase.load();
        chunks = knowledgeBase.allChunks();
        assertThat(chunks).as("知识库应能加载出规则片段").isNotEmpty();
    }

    @Test
    @DisplayName("评测集规模与字段：30 条以上，每题至少 2 个关键词且来源合法")
    void shouldLoadWellFormedCases() {
        List<RagEvalCase> cases = new RagEvalDataset().cases();

        assertThat(cases).hasSizeGreaterThanOrEqualTo(30);
        for (RagEvalCase evalCase : cases) {
            assertThat(evalCase.question()).as("问题不能为空").isNotBlank();
            assertThat(evalCase.expectedKeywords()).as("每题至少 2 个期望关键词：%s", evalCase.question()).
                    hasSizeGreaterThanOrEqualTo(2);
            assertThat(evalCase.expectedKeywords()).allMatch(keyword -> keyword != null && !keyword.isBlank());
            assertThat(KNOWLEDGE_SOURCES).as("来源必须是现有知识文件：%s", evalCase.sourceHint()).
                    contains(evalCase.sourceHint());
        }
    }

    @Test
    @DisplayName("期望关键词必须真实出现在对应知识文件的片段里")
    void shouldGroundKeywordsInKnowledgeFiles() {
        assertGrounded(new RagEvalDataset().cases());
    }

    @Test
    @DisplayName("独立报告留出集至少 100 题且关键词可溯源")
    void independentHoldoutEvalShouldBeLargeAndGrounded() {
        List<RagEvalCase> cases = new RagEvalDataset("eval/rag-holdout-eval.jsonl").cases();

        assertThat(cases).hasSizeGreaterThanOrEqualTo(100);
        for (RagEvalCase evalCase : cases) {
            assertThat(evalCase.question()).isNotBlank();
            assertThat(evalCase.expectedKeywords()).hasSizeGreaterThanOrEqualTo(2);
            assertThat(evalCase.expectedKeywords()).allMatch(keyword -> keyword != null && !keyword.isBlank());
            assertThat(KNOWLEDGE_SOURCES).contains(evalCase.sourceHint());
        }
        assertGrounded(cases);
    }

    @Test
    @DisplayName("冻结留出集 100 题且关键词可溯源")
    void frozenHoldoutShouldBeLargeAndGrounded() {
        List<RagEvalCase> cases = new RagEvalDataset("eval/rag-holdout-frozen.jsonl").cases();

        assertThat(cases).hasSize(100);
        for (RagEvalCase evalCase : cases) {
            assertThat(evalCase.question()).isNotBlank();
            assertThat(evalCase.expectedKeywords()).hasSizeGreaterThanOrEqualTo(2);
            assertThat(evalCase.expectedKeywords()).allMatch(keyword -> keyword != null && !keyword.isBlank());
            assertThat(KNOWLEDGE_SOURCES).contains(evalCase.sourceHint());
        }
        assertGrounded(cases);
    }

    private void assertGrounded(List<RagEvalCase> cases) {
        for (RagEvalCase evalCase : cases) {
            for (String keyword : evalCase.expectedKeywords()) {
                boolean found = chunks.stream().
                        filter(chunk -> evalCase.sourceHint().equals(chunk.source())).
                        anyMatch(chunk -> normalize(chunk.title() + "\n" + chunk.content()).
                                contains(normalize(keyword)));
                assertThat(found).
                        as("关键词「%s」不在 %s 中（题目：%s）", keyword, evalCase.sourceHint(), evalCase.question()).
                        isTrue();
            }
        }
    }

    /** 与 RagEvaluator 相同的归一化：去掉空白再比较，避免「48 小时」这类空格差异造成误判 */
    private String normalize(String text) {
        return text == null ? "" : text.replaceAll("\\s+", "").toLowerCase(Locale.ROOT);
    }
}
