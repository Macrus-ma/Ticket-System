package com.ticket.agent.application.eval;

import com.ticket.agent.application.CitationFormatter;
import com.ticket.agent.infrastructure.config.AgentAiProperties;
import com.ticket.agent.infrastructure.rag.HybridRetriever;
import com.ticket.agent.infrastructure.rag.embedding.LocalHashEmbeddingModel;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;

class RagHoldoutEvalTest {

    @Test
    @DisplayName("离线留出集分别统计召回率、引用与不可回答问题")
    void reportRetrievalCitationAndUnsupportedQuestionsSeparately() throws IOException {
        AgentAiProperties properties = new AgentAiProperties();
        RagEvalFixtures.Assembly assembly = RagEvalFixtures.assemble(
                new LocalHashEmbeddingModel(properties.getEmbedding().getDimensions()), properties);
        HybridRetriever retriever = assembly.retriever();
        RagEvalDataset dataset = new RagEvalDataset("eval/rag-holdout.jsonl");
        EvalReport report = new RagEvaluator(dataset, retriever).evaluate(3, 3);

        long correctCitations = dataset.cases().stream().filter(item -> CitationFormatter.sources(
                        retriever.retrieve(item.question(), 3).knowledgeChunks()).stream().
                        anyMatch(source -> source.endsWith("（" + item.sourceHint() + "）"))).count();

        ClassPathResource unsupported = new ClassPathResource("eval/rag-no-answer.txt");
        var questions = unsupported.getContentAsString(StandardCharsets.UTF_8).lines().
                filter(line -> !line.isBlank()).toList();
        long unsupportedWithHits = questions.stream().
                filter(question -> !retriever.retrieve(question, 3).knowledgeChunks().isEmpty()).count();
        System.out.printf("RAG holdout: recall@3=%.4f, citations=%d/%d, unsupported with hits=%d/%d%n",
                report.recallAtK(), correctCitations, report.totalQuestions(), unsupportedWithHits, questions.size());
        assertThat(report.totalQuestions()).isEqualTo(5);
        assertThat(questions).hasSize(3);
        assertThat(report.recallAtK()).isGreaterThan(0);
        assertThat(correctCitations).isGreaterThan(0);
    }
}
