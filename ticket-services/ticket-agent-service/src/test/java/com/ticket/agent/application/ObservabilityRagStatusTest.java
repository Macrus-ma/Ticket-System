package com.ticket.agent.application;

import com.ticket.agent.infrastructure.config.AgentAiProperties;
import com.ticket.agent.infrastructure.rag.ElasticsearchKnowledgeStore;
import com.ticket.agent.infrastructure.rag.HybridRetriever;
import com.ticket.agent.infrastructure.rag.KnowledgeBase;
import com.ticket.agent.infrastructure.rag.KnowledgeVectorSearcher;
import com.ticket.agent.infrastructure.rag.KnowledgeVersionManager;
import com.ticket.agent.interfaces.dto.RagStatusResponse;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class ObservabilityRagStatusTest {

    @Test
    @DisplayName("RAG 状态暴露 active 索引、映射版本与 reranker 实际激活状态")
    void exposesRagStatus() {
        AgentAiProperties properties = new AgentAiProperties();
        KnowledgeVersionManager manager = new KnowledgeVersionManager(null, null, properties) {
            @Override
            public ActiveKnowledge current() {
                return new ActiveKnowledge(7L, 3, "ollama", "qwen3-embedding:0.6b", 1024,
                        "ticket-knowledge-v3-cjk", List.of(), false);
            }
        };
        KnowledgeBase knowledgeBase = new KnowledgeBase();
        KnowledgeVectorSearcher vectorSearcher = new KnowledgeVectorSearcher() {
            @Override
            public boolean isReady() {
                return false;
            }

            @Override
            public List<VectorHit> search(String query, int topK) {
                return List.of();
            }
        };
        HybridRetriever retriever = new HybridRetriever(knowledgeBase,
                (query, limit) -> List.of(), vectorSearcher, properties, null);
        ObservabilityServiceImpl service = new ObservabilityServiceImpl(null, null, null, retriever, manager,
                new ElasticsearchKnowledgeStore(properties), properties);

        RagStatusResponse status = service.ragStatus();

        assertThat(status.activeVersionId()).isEqualTo(7L);
        assertThat(status.activeIndexName()).isEqualTo("ticket-knowledge-v3-cjk");
        assertThat(status.indexMappingVersion()).isEqualTo("cjk");
        assertThat(status.esConfigured()).isFalse();
        assertThat(status.esIndexReady()).isNull();
        assertThat(status.retrievalMode()).isEqualTo("es");
        assertThat(status.rerankerEnabled()).isTrue();
        assertThat(status.rerankerActive()).isFalse();
    }
}
