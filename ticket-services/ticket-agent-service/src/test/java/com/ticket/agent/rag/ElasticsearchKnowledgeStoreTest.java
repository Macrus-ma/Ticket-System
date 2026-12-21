package com.ticket.agent.rag;

import com.ticket.agent.config.AgentAiProperties;
import com.ticket.agent.entity.KnowledgeChunk;
import com.ticket.agent.entity.StoredKnowledgeChunk;
import com.ticket.agent.rag.embedding.LocalHashEmbeddingModel;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 真实 ES 集群集成测试（显式开启，普通 CI 跳过）：向多节点 ES 写入 1500 条合成片段并做 dense_vector kNN 检索。
 * 运行：设置 TICKET_ES_IT=true 与 ELASTICSEARCH_URIS（如 3 节点
 * http://127.0.0.1:9200,http://127.0.0.1:9201,http://127.0.0.1:9202）。
 */
class ElasticsearchKnowledgeStoreTest {

    private static final int CHUNK_COUNT = 1500;

    private static final int DIMENSIONS = 128;

    @org.junit.jupiter.api.Tag("external")
    @Test
    @DisplayName("多节点 ES 集群支持 1500 条合成片段建索引与 kNN 检索")
    void indexesAndSearchesSyntheticCorpusOnRealCluster() {
        assertTrue("true".equalsIgnoreCase(System.getenv("TICKET_ES_IT")),
                "未设置 TICKET_ES_IT=true，无法执行真实 ES 集群集成测试");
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

    @org.junit.jupiter.api.Tag("external")
    @Test
    @DisplayName("真实 ES 支持 BM25 关键词检索，标题命中权重更高并映射完整片段字段")
    void searchesKeywordByBm25OnRealCluster() {
        assertTrue("true".equalsIgnoreCase(System.getenv("TICKET_ES_IT")),
                "未设置 TICKET_ES_IT=true，无法执行真实 ES 集群集成测试");
        AgentAiProperties properties = new AgentAiProperties();
        String uris = System.getenv().getOrDefault("ELASTICSEARCH_URIS", "http://127.0.0.1:9200");
        properties.getKnowledge().setElasticsearchUris(Arrays.stream(uris.split(",")).map(String::trim).toList());
        properties.getKnowledge().setElasticsearchTimeoutMs(5000L);
        String indexName = "ticket-knowledge-keyword-it-" + System.currentTimeMillis();
        LocalHashEmbeddingModel embedding = new LocalHashEmbeddingModel(DIMENSIONS);
        List<StoredKnowledgeChunk> chunks = keywordChunks(embedding);

        ElasticsearchKnowledgeStore store = new ElasticsearchKnowledgeStore(properties);
        try {
            store.replaceIndex(indexName, DIMENSIONS, chunks);

            List<KnowledgeChunk> hits = store.searchKeyword(indexName, "退票手续费", 2);

            assertThat(hits).hasSize(2);
            assertThat(hits.get(0).title()).isEqualTo("退票手续费说明");
            assertThat(hits).allMatch(hit -> "keyword-bm25-it.md".equals(hit.source()));
            assertThat(hits).allMatch(hit -> !hit.content().isBlank());
            assertThat(hits).allMatch(hit -> "退票,手续费".equals(hit.keywords()));
            assertThat(store.searchKeyword(indexName, "  ", 2)).isEmpty();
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

    @Test
    @DisplayName("ES 未配置时空白关键词查询直接返回空列表")
    void returnsEmptyForBlankKeywordQueryWhenDisabled() {
        ElasticsearchKnowledgeStore store = new ElasticsearchKnowledgeStore(new AgentAiProperties());
        try {
            assertThat(store.searchKeyword("ticket-knowledge-v1", " ", 3)).isEmpty();
        } finally {
            store.close();
        }
    }

    private List<StoredKnowledgeChunk> keywordChunks(LocalHashEmbeddingModel embedding) {
        List<StoredKnowledgeChunk> chunks = new ArrayList<>();
        chunks.add(keywordChunk(embedding, 1L, "退票手续费说明",
                "开演前 7 天以上申请退票不收取手续费，15 天内收取 10% 手续费。"));
        chunks.add(keywordChunk(embedding, 2L, "退票流程说明",
                "退票手续费按申请时间分档计算，票款原路退回。"));
        chunks.add(keywordChunk(embedding, 3L, "发票开具说明",
                "订票成功后可在订单详情页申请电子发票。"));
        return chunks;
    }

    private StoredKnowledgeChunk keywordChunk(LocalHashEmbeddingModel embedding, long id, String title,
                                              String content) {
        return new StoredKnowledgeChunk(id, 88L, id, 0, title, content, "退票,手续费",
                "keyword-bm25-it.md", "hash-" + id, floats(embedding.embedText(content)));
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
