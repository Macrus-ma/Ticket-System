package com.ticket.agent.application.eval;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ticket.agent.domain.model.KnowledgeChunk;
import com.ticket.agent.infrastructure.config.AgentAiProperties;
import com.ticket.agent.infrastructure.rag.KnowledgeBase;
import com.ticket.agent.infrastructure.rag.KnowledgeSnapshot;
import com.ticket.agent.infrastructure.rag.KnowledgeSnapshotStore;
import com.ticket.agent.infrastructure.rag.embedding.LocalHashEmbeddingModel;
import com.ticket.agent.support.InMemoryAgentKvStore;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.ai.document.Document;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.SimpleVectorStore;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 容量测试：正式知识库保持 100+ 真实片段，另生成 1500 条合成片段验证向量索引与 Redis 快照容量。
 * 合成片段只在测试代码内生成，不进入 classpath 正式知识库，也不参与 41 题指标。
 */
class SyntheticKnowledgeCapacityTest {

    private static final int SYNTHETIC_CHUNK_COUNT = 1500;

    private static final int VECTOR_DIMENSIONS = 128;

    @Test
    @DisplayName("正式知识库 100+ 真实片段，合成 1500 条片段不进入正式知识库")
    void formalKnowledgeStaysIndependentFromSyntheticCorpus() {
        KnowledgeBase knowledgeBase = new KnowledgeBase();
        knowledgeBase.load();
        List<KnowledgeChunk> formal = knowledgeBase.allChunks();

        assertThat(formal).hasSizeGreaterThanOrEqualTo(100);
        assertThat(formal).noneMatch(chunk -> chunk.title().startsWith("容量测试片段-"));
        assertThat(syntheticChunks()).hasSize(SYNTHETIC_CHUNK_COUNT);
    }

    @Test
    @DisplayName("1500 条合成片段可构建内存向量索引并完成检索")
    void syntheticCorpusFitsVectorIndex() {
        LocalHashEmbeddingModel embedding = new LocalHashEmbeddingModel(VECTOR_DIMENSIONS);
        SimpleVectorStore store = SimpleVectorStore.builder(embedding).build();
        List<Document> documents = new ArrayList<>(SYNTHETIC_CHUNK_COUNT);
        for (KnowledgeChunk chunk : syntheticChunks()) {
            Map<String, Object> metadata = new HashMap<>();
            metadata.put("title", chunk.title());
            metadata.put("source", chunk.source());
            metadata.put("keywords", chunk.keywords());
            documents.add(new Document(chunk.title(), chunk.content(), metadata));
        }
        store.add(documents);

        List<Document> hits = store.similaritySearch(SearchRequest.builder().
                query(syntheticChunks().get(1234).content()).topK(3).similarityThreshold(0.0).build());

        // 本地哈希向量维度有限，多个只差编号的合成片段可能得到相同相似度；这里验证容量索引可建可查
        assertThat(hits).hasSize(3);
        assertThat(hits).allMatch(hit -> "synthetic-capacity.md".equals(hit.getMetadata().get("source")));
        assertThat(hits.get(0).getScore()).isGreaterThan(0.9);
    }

    @Test
    @DisplayName("1500 条片段与向量快照可写入 Redis 键值存储并完整读回")
    void syntheticSnapshotFitsRedisStore() {
        LocalHashEmbeddingModel embedding = new LocalHashEmbeddingModel(VECTOR_DIMENSIONS);
        List<com.ticket.agent.domain.model.StoredKnowledgeChunk> stored = new ArrayList<>();
        int index = 0;
        for (KnowledgeChunk chunk : syntheticChunks()) {
            List<Float> vector = new ArrayList<>();
            for (float value : embedding.embedText(chunk.content())) {
                vector.add(value);
            }
            stored.add(new com.ticket.agent.domain.model.StoredKnowledgeChunk((long) index, 77L, (long) index,
                    index, chunk.title(), chunk.content(), chunk.keywords(), chunk.source(), "hash-" + index,
                    vector));
            index++;
        }
        KnowledgeSnapshotStore snapshotStore = new KnowledgeSnapshotStore(new InMemoryAgentKvStore(),
                new AgentAiProperties(), new ObjectMapper());

        boolean saved = snapshotStore.save(new KnowledgeSnapshot(77L, 7, "local", "local-hash",
                VECTOR_DIMENSIONS, stored));
        KnowledgeSnapshot loaded = snapshotStore.find(77L).orElseThrow();

        assertThat(saved).isTrue();
        assertThat(loaded.chunks()).hasSize(SYNTHETIC_CHUNK_COUNT);
        assertThat(loaded.dimensions()).isEqualTo(VECTOR_DIMENSIONS);
        assertThat(loaded.chunks().get(1234).embedding()).hasSize(VECTOR_DIMENSIONS);
    }

    private List<KnowledgeChunk> syntheticChunks() {
        List<KnowledgeChunk> chunks = new ArrayList<>(SYNTHETIC_CHUNK_COUNT);
        for (int i = 0; i < SYNTHETIC_CHUNK_COUNT; i++) {
            String title = "容量测试片段-" + i;
            String content = "这是仅用于容量测试的合成规则片段，编号 " + i + "，主题为场馆排座与入场动线说明。"
                    + "合成内容不进入正式知识库，也不参与 41 题检索指标。";
            chunks.add(new KnowledgeChunk(title, content, "容量测试,合成", "synthetic-capacity.md"));
        }
        return chunks;
    }
}
