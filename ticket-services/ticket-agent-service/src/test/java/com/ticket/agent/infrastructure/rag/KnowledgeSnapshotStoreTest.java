package com.ticket.agent.infrastructure.rag;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ticket.agent.domain.model.StoredKnowledgeChunk;
import com.ticket.agent.infrastructure.config.AgentAiProperties;
import com.ticket.agent.support.InMemoryAgentKvStore;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.ai.document.Document;
import org.springframework.ai.embedding.Embedding;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.embedding.EmbeddingRequest;
import org.springframework.ai.embedding.EmbeddingResponse;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.SimpleVectorStore;
import org.springframework.core.io.ByteArrayResource;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class KnowledgeSnapshotStoreTest {

    @Test
    @DisplayName("Redis 快照读写保留版本元数据与预计算向量")
    void savesAndLoadsSnapshot() {
        InMemoryAgentKvStore kvStore = new InMemoryAgentKvStore();
        AgentAiProperties properties = new AgentAiProperties();
        KnowledgeSnapshotStore store = new KnowledgeSnapshotStore(kvStore, properties, new ObjectMapper());
        KnowledgeSnapshot snapshot = new KnowledgeSnapshot(99L, 3, "openai", "qwen3-embedding:0.6b", 2,
                List.of(new StoredKnowledgeChunk(1L, 99L, 10L, 0, "标题", "片段正文", "退票",
                        "rules.md", "hash", List.of(1f, 0f))));

        assertThat(store.save(snapshot)).isTrue();
        KnowledgeSnapshot loaded = store.find(99L).orElseThrow();
        assertThat(loaded.versionId()).isEqualTo(99L);
        assertThat(loaded.embeddingModel()).isEqualTo("qwen3-embedding:0.6b");
        assertThat(loaded.chunks()).singleElement().satisfies(chunk -> {
            assertThat(chunk.title()).isEqualTo("标题");
            assertThat(chunk.embedding()).containsExactly(1f, 0f);
        });

        kvStore.setAvailable(false);
        assertThat(store.save(snapshot)).isFalse();
        assertThat(store.find(99L)).isEmpty();
    }

    @Test
    @DisplayName("快照可加载为内存 SimpleVectorStore 并用预计算向量检索")
    void loadsSnapshotIntoSimpleVectorStoreWithPrecomputedVectors() throws Exception {
        ObjectMapper objectMapper = new ObjectMapper();
        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("title", "退票时间与手续费");
        metadata.put("source", "refund-rules.md");
        metadata.put("keywords", "退票");
        Map<String, Object> content = new LinkedHashMap<>();
        content.put("id", "1");
        content.put("text", "开演前 7 天以上不收取手续费");
        content.put("metadata", metadata);
        content.put("embedding", List.of(1f, 0f));
        Map<String, Object> persisted = new LinkedHashMap<>();
        persisted.put("1", content);
        byte[] json = objectMapper.writeValueAsBytes(persisted);

        EmbeddingModel queryModel = new EmbeddingModel() {
            @Override
            public EmbeddingResponse call(EmbeddingRequest request) {
                return new EmbeddingResponse(List.of(new Embedding(new float[]{1f, 0f}, 0)));
            }

            @Override
            public float[] embed(Document document) {
                return new float[]{1f, 0f};
            }

            @Override
            public float[] embed(String text) {
                return new float[]{1f, 0f};
            }
        };
        SimpleVectorStore store = SimpleVectorStore.builder(queryModel).build();
        store.load(new ByteArrayResource(json));

        List<Document> hits = store.similaritySearch(SearchRequest.builder().
                query("退票手续费").topK(1).similarityThreshold(0.0).build());

        assertThat(hits).singleElement().satisfies(hit -> {
            assertThat(hit.getText()).contains("7 天以上不收取手续费");
            assertThat(hit.getMetadata()).containsEntry("title", "退票时间与手续费");
        });
    }
}
