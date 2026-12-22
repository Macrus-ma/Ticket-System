package com.ticket.agent.rag;

import com.ticket.agent.config.AgentAiProperties;
import com.ticket.agent.entity.KnowledgeChunk;
import com.ticket.agent.entity.KnowledgeDocument;
import com.ticket.agent.entity.KnowledgeVersion;
import com.ticket.agent.entity.StoredKnowledgeChunk;
import com.ticket.agent.enums.KnowledgeVersionStatus;
import com.ticket.agent.rag.embedding.LocalHashEmbeddingModel;
import com.ticket.agent.rag.embedding.ResilientEmbeddingQueryService;
import com.ticket.agent.repository.KnowledgeRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.ai.embedding.EmbeddingModel;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.Executors;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 关键词检索路由：active 版本优先走 ES BM25，ES 停用、classpath 默认知识库或 ES 异常时
 * 回退到 {@link KnowledgeBase} 内存 BM25；不连接真实 ES。
 */
class RuntimeKnowledgeVectorIndexKeywordTest {

    @Test
    @DisplayName("active 版本优先走 ES BM25 关键词检索并透传索引名与条数")
    void usesEsKeywordSearchForActiveVersion() {
        Fixture fixture = new Fixture(true, List.of(new StoredKnowledgeChunk(1L, 5L, 10L, 0,
                "退票时间与手续费", "开演前 7 天以上不收取手续费", "退票", "refund-rules.md", "hash-1",
                List.of(1f, 0f))));
        List<KnowledgeChunk> esHits = List.of(new KnowledgeChunk("ES 命中", "ES 返回的片段内容", "退票", "es.md"));
        fixture.es.result = esHits;

        List<KnowledgeChunk> hits = fixture.index.searchKeyword("退票手续费", 3);

        assertThat(hits).isEqualTo(esHits);
        assertThat(fixture.es.calls).containsExactly("ticket-knowledge-v5-cjk|退票手续费|3");
    }

    @Test
    @DisplayName("ES 停用时关键词检索回退内存 BM25")
    void fallsBackToMemoryBm25WhenEsDisabled() {
        Fixture fixture = new Fixture(false, List.of(new StoredKnowledgeChunk(1L, 5L, 10L, 0,
                "退票时间与手续费", "开演前 7 天以上不收取手续费", "退票", "refund-rules.md", "hash-1",
                List.of(1f, 0f))));
        fixture.es.result = List.of(new KnowledgeChunk("ES 命中", "不应返回", "退票", "es.md"));

        List<KnowledgeChunk> hits = fixture.index.searchKeyword("退票手续费", 3);

        assertThat(hits).singleElement().satisfies(chunk -> {
            assertThat(chunk.title()).isEqualTo("退票时间与手续费");
            assertThat(chunk.source()).isEqualTo("refund-rules.md");
        });
        assertThat(fixture.es.calls).isEmpty();
    }

    @Test
    @DisplayName("classpath 默认知识库不访问 ES，直接走内存 BM25")
    void usesMemoryBm25ForClasspathFallback() {
        KnowledgeBase knowledgeBase = new KnowledgeBase();
        knowledgeBase.load();
        KnowledgeVersionManager manager = new KnowledgeVersionManager(new TestRepository(Optional.empty()),
                knowledgeBase, new AgentAiProperties());
        manager.initialize();
        FakeElasticsearchStore es = new FakeElasticsearchStore(true);
        es.result = List.of(new KnowledgeChunk("ES 命中", "不应返回", "退票", "es.md"));
        AgentAiProperties properties = new AgentAiProperties();
        RuntimeKnowledgeVectorIndex index = new RuntimeKnowledgeVectorIndex(manager, knowledgeBase, null,
                queryService(null, properties), properties, es, null, null);

        List<KnowledgeChunk> hits = index.searchKeyword("退票手续费", 3);

        assertThat(manager.current().classpathFallback()).isTrue();
        assertThat(hits).isEqualTo(knowledgeBase.retrieve("退票手续费", 3));
        assertThat(hits).isNotEmpty();
        assertThat(es.calls).isEmpty();
    }

    @Test
    @DisplayName("ES 关键词检索异常时记录告警并回退内存 BM25")
    void fallsBackToMemoryBm25WhenEsKeywordSearchFails() {
        List<StoredKnowledgeChunk> chunks = List.of(new StoredKnowledgeChunk(1L, 5L, 10L, 0,
                "退票时间与手续费", "开演前 7 天以上不收取手续费", "退票", "refund-rules.md", "hash-1",
                List.of(1f, 0f)));
        Fixture fixture = new Fixture(true, chunks);
        fixture.es.failure = new IllegalStateException("ES 节点全部不可用");

        List<KnowledgeChunk> hits = fixture.index.searchKeyword("退票手续费", 3);

        assertThat(hits).singleElement().satisfies(chunk -> {
            assertThat(chunk.title()).isEqualTo("退票时间与手续费");
            assertThat(chunk.source()).isEqualTo("refund-rules.md");
        });
        assertThat(fixture.es.calls).containsExactly("ticket-knowledge-v5-cjk|退票手续费|3");
        // 再查一次仍然回退成功，说明异常没有被吞成空命中
        assertThat(fixture.index.searchKeyword("退票手续费", 3)).hasSize(1);
    }

    @Test
    @DisplayName("空白关键词查询直接返回空列表且不访问 ES")
    void returnsEmptyForBlankQuery() {
        Fixture fixture = new Fixture(true, List.of());

        assertThat(fixture.index.searchKeyword("  ", 3)).isEmpty();
        assertThat(fixture.index.searchKeyword(null, 3)).isEmpty();
        assertThat(fixture.es.calls).isEmpty();
    }

    @Test
    @DisplayName("显式 memory 模式即使 ES 启用也不访问 ES 关键词，直接走内存 BM25")
    void memoryModeBypassesEsKeywordSearch() {
        Fixture fixture = new Fixture(true, List.of(new StoredKnowledgeChunk(1L, 5L, 10L, 0,
                "退票时间与手续费", "开演前 7 天以上不收取手续费", "退票", "refund-rules.md", "hash-1",
                List.of(1f, 0f))), "memory");
        fixture.es.result = List.of(new KnowledgeChunk("ES 命中", "不应返回", "退票", "es.md"));

        List<KnowledgeChunk> hits = fixture.index.searchKeyword("退票手续费", 3);

        assertThat(fixture.es.calls).isEmpty();
        assertThat(hits).singleElement().satisfies(chunk -> assertThat(chunk.source()).isEqualTo("refund-rules.md"));
    }

    @Test
    @DisplayName("显式 memory 模式使用内存向量索引，不访问 ES 向量搜索")
    void memoryModeBypassesEsVectorSearch() {
        Fixture fixture = new Fixture(true, List.of(new StoredKnowledgeChunk(1L, 5L, 10L, 0,
                "退票时间与手续费", "开演前 7 天以上不收取手续费", "退票", "refund-rules.md", "hash-1",
                java.util.Collections.nCopies(16, 0f))), "memory");

        List<RuntimeKnowledgeVectorIndex.VectorHit> hits = fixture.index.search("退票手续费", 3);

        assertThat(fixture.es.vectorCalls).isEmpty();
        assertThat(hits).isNotEmpty();
    }

    private static final class Fixture {

        private final FakeElasticsearchStore es;

        private final RuntimeKnowledgeVectorIndex index;

        private Fixture(boolean esEnabled, List<StoredKnowledgeChunk> chunks) {
            this(esEnabled, chunks, "es");
        }

        private Fixture(boolean esEnabled, List<StoredKnowledgeChunk> chunks, String retrievalMode) {
            AgentAiProperties properties = new AgentAiProperties();
            properties.getKnowledge().setVersionPollIntervalMs(100L);
            properties.getRag().setRetrievalMode(retrievalMode);
            properties.getRag().setSimilarityThreshold(0D);
            KnowledgeBase knowledgeBase = new KnowledgeBase();
            knowledgeBase.load();
            int dimensions = chunks.isEmpty() ? 2 : chunks.get(0).embedding().size();
            KnowledgeVersion version = new KnowledgeVersion(5L, 5, KnowledgeVersionStatus.ACTIVE, "测试",
                    chunks.size(), "local", "test-model", dimensions, 1L, LocalDateTime.now(), LocalDateTime.now());
            KnowledgeVersionManager manager = new KnowledgeVersionManager(
                    new TestRepository(Optional.of(version), chunks), knowledgeBase, properties);
            manager.initialize();
            this.es = new FakeElasticsearchStore(esEnabled);
            EmbeddingModel embedding = new LocalHashEmbeddingModel(dimensions);
            this.index = new RuntimeKnowledgeVectorIndex(manager, knowledgeBase, embedding,
                    queryService(embedding, properties), properties, es, null, null);
        }
    }

    private static ResilientEmbeddingQueryService queryService(EmbeddingModel embedding,
                                                               AgentAiProperties properties) {
        return new ResilientEmbeddingQueryService(embedding, properties,
                Executors.newVirtualThreadPerTaskExecutor());
    }

    /** 代理式假 ES：只记录关键词请求并按配置返回/抛错；基类未配置 URI 保持关闭，避免任何真实连接 */
    private static final class FakeElasticsearchStore extends ElasticsearchKnowledgeStore {

        private final boolean enabled;

        private final List<String> calls = new ArrayList<>();

        private List<KnowledgeChunk> result = List.of();

        private RuntimeException failure;

        private final List<String> vectorCalls = new ArrayList<>();

        private FakeElasticsearchStore(boolean enabled) {
            super(new AgentAiProperties());
            this.enabled = enabled;
        }

        @Override
        public boolean isEnabled() {
            return enabled;
        }

        @Override
        public List<KnowledgeChunk> searchKeyword(String index, String query, int topK) {
            calls.add(index + "|" + query + "|" + topK);
            if (failure != null) {
                throw failure;
            }
            return result;
        }

        @Override
        public List<KnowledgeVectorSearcher.VectorHit> search(String index, List<Float> queryVector, int topK,
                                                              double minSimilarity) {
            vectorCalls.add(index);
            return List.of();
        }
    }

    /** 只读假仓储：active 为空时模拟未发布版本，触发 classpath 默认知识库 */
    private static final class TestRepository implements KnowledgeRepository {

        private final Optional<KnowledgeVersion> active;

        private final List<StoredKnowledgeChunk> chunks;

        private TestRepository(Optional<KnowledgeVersion> active) {
            this(active, List.of());
        }

        private TestRepository(Optional<KnowledgeVersion> active, List<StoredKnowledgeChunk> chunks) {
            this.active = active;
            this.chunks = List.copyOf(chunks);
        }

        @Override
        public List<KnowledgeVersion> listVersions() {
            return active.map(List::of).orElse(List.of());
        }

        @Override
        public Optional<KnowledgeVersion> findVersion(Long id) {
            return active;
        }

        @Override
        public Optional<KnowledgeVersion> findActiveVersion() {
            return active;
        }

        @Override
        public List<KnowledgeDocument> findDocuments(Long versionId) {
            return List.of();
        }

        @Override
        public List<StoredKnowledgeChunk> findChunks(Long versionId) {
            return chunks;
        }

        @Override
        public int nextVersionNo() {
            return 1;
        }

        @Override
        public void insertVersion(KnowledgeVersion version) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void insertDocuments(List<KnowledgeDocument> documents) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void insertChunks(List<StoredKnowledgeChunk> chunks) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void updateChunkEmbeddings(List<StoredKnowledgeChunk> chunks) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void updateVersionEmbedding(KnowledgeVersion version) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void retireActiveVersions() {
            throw new UnsupportedOperationException();
        }

        @Override
        public void activateVersion(Long versionId, LocalDateTime publishedAt) {
            throw new UnsupportedOperationException();
        }
    }
}
