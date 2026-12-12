package com.ticket.agent.application.eval;

import com.ticket.agent.application.CitationFormatter;
import com.ticket.agent.infrastructure.config.AgentAiProperties;
import com.ticket.agent.infrastructure.rag.HybridRetriever;
import com.ticket.agent.infrastructure.rag.KnowledgeBase;
import com.ticket.agent.infrastructure.rag.KnowledgeVectorIndex;
import com.ticket.agent.infrastructure.rag.embedding.LocalHashEmbeddingModel;
import org.junit.jupiter.api.Test;
import org.springframework.ai.vectorstore.SimpleVectorStore;
import org.springframework.core.io.ClassPathResource;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RagHoldoutEvalTest {

    @Test
    void reportRetrievalCitationAndUnsupportedQuestionsSeparately() throws IOException {
        AgentAiProperties properties = new AgentAiProperties();
        KnowledgeBase knowledgeBase = new KnowledgeBase();
        knowledgeBase.load();
        var embedding = new LocalHashEmbeddingModel(properties.getEmbedding().getDimensions());
        var vectorStore = SimpleVectorStore.builder(embedding).build();
        var index = new KnowledgeVectorIndex(knowledgeBase, vectorStore, properties);
        index.buildIndex();
        HybridRetriever retriever = new HybridRetriever(knowledgeBase, index, properties);
        RagEvalDataset dataset = new RagEvalDataset("eval/rag-holdout.jsonl");
        EvalReport report = new RagEvaluator(dataset, retriever).evaluate(3, 3);

        long correctCitations = dataset.cases().stream().filter(item -> CitationFormatter.sources(
                        retriever.retrieve(item.question(), 3).knowledgeChunks()).stream()
                        .anyMatch(source -> source.endsWith("（" + item.sourceHint() + "）"))).count();

        ClassPathResource unsupported = new ClassPathResource("eval/rag-no-answer.txt");
        var questions = unsupported.getContentAsString(StandardCharsets.UTF_8).lines()
                .filter(line -> !line.isBlank()).toList();
        long unsupportedWithHits = questions.stream()
                .filter(question -> !retriever.retrieve(question, 3).knowledgeChunks().isEmpty()).count();
        System.out.printf("RAG holdout: recall@3=%.4f, citations=%d/%d, unsupported with hits=%d/%d%n",
                report.recallAtK(), correctCitations, report.totalQuestions(), unsupportedWithHits, questions.size());
        assertEquals(5, report.totalQuestions());
        assertEquals(3, questions.size());
        assertTrue(report.recallAtK() > 0);
        assertTrue(correctCitations > 0);
    }
}
