package com.ticket.agent.infrastructure.rag;

import com.ticket.agent.domain.model.KnowledgeChunk;
import com.ticket.agent.domain.model.StoredKnowledgeChunk;
import com.ticket.agent.infrastructure.config.AgentAiProperties;
import com.ticket.agent.infrastructure.rag.embedding.LocalHashEmbeddingModel;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * 真实 ES 集群集成测试（显式开启，普通 CI 跳过）：向多节点 ES 写入 1500 条合成片段并做 dense_vector kNN 检索。
 * 运行：设置 TICKET_ES_IT=true 与 ELASTICSEARCH_URIS（如 3 节点
 * http://127.0.0.1:9200,http://127.0.0.1:9201,http://127.0.0.1:9202）。
 */
class ElasticsearchKnowledgeStoreTest {

    private static final int CHUNK_COUNT = 1500;

    private static final int DIMENSIONS = 128;

    @Test
    @DisplayName("多节点 ES 集群支持 1500 条合成片段建索引与 kNN 检索")
    void indexesAndSearchesSyntheticCorpusOnRealCluster() {
        assumeTrue("true".equalsIgnoreCase(System.getenv("TICKET_ES_IT")),
                "未设置 TICKET_ES_IT=true，跳过真实 ES 集群集成测试");
        AgentAiProperties properties = new AgentAiProperties();
        String uris = System.getenv().getOrDefault("ELASTICSEARCH_URIS",
                "http://127.0.0.1:9200,http://127.0.0.1:9201,http://127.0.0.1:9202");
        properties.getKnowledge().setElasticsearchUris(Arrays.stream(uris.split(",")).map(String::trim).toList());
        properties.getKnowledge().setElasticsearchTimeoutMs(5000L);
        String indexName = "ticket-knowledge-it-" + System.currentTimeMillis();
        LocalHashEmbeddingModel embedding = new LocalHashEmbeddingModel(DIMENSIONS);
        List<StoredKnowledgeChunk> chunks = syntheticChunks(embedding);

        ElasticsearchKnowledgeStore store = new ElasticsearchKnowledgeStore(properties);
        try {
            assertThat(store.isEnabled()).isTrue();
            store.replaceIndex(indexName, DIMENSIONS, chunks);
            assertThat(store.indexExists(indexName)).isTrue();

            List<Float> queryVector = floats(embedding.embedText(chunks.get(1234).content()));
            List<KnowledgeVectorSearcher.VectorHit> hits = store.search(indexName, queryVector, 3, 0.0D);

            assertThat(hits).hasSize(3);
            assertThat(hits).allMatch(hit -> "synthetic-capacity.md".equals(hit.chunk().source()));
            assertThat(hits.get(0).similarity()).isGreaterThan(0.5D);
        } finally {
            try {
                if (store.isEnabled() && store.indexExists(indexName)) {
                    store.deleteIndex(indexName);
                }
            } finally {
                store.close();
            }
        }
    }

    private List<StoredKnowledgeChunk> syntheticChunks(LocalHashEmbeddingModel embedding) {
        List<StoredKnowledgeChunk> chunks = new ArrayList<>(CHUNK_COUNT);
        for (int i = 0; i < CHUNK_COUNT; i++) {
            String content = "这是仅用于 ES 容量测试的合成规则片段，编号 " + i + "，主题为场馆排座与入场动线说明。";
            chunks.add(new StoredKnowledgeChunk((long) i, 88L, (long) i, i, "容量测试片段-" + i, content,
                    "容量测试,合成", "synthetic-capacity.md", "hash-" + i, floats(embedding.embedText(content))));
        }
        return chunks;
    }

    private List<Float> floats(float[] vector) {
        List<Float> values = new ArrayList<>(vector.length);
        for (float value : vector) {
            values.add(value);
        }
        return values;
    }
}
