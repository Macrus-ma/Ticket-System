package com.ticket.agent.rag;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ticket.agent.config.AgentAiProperties;
import com.ticket.agent.entity.KnowledgeDocument;
import com.ticket.agent.entity.KnowledgeVersion;
import com.ticket.agent.entity.StoredKnowledgeChunk;
import com.ticket.agent.enums.KnowledgeVersionStatus;
import com.ticket.agent.rag.embedding.ResilientEmbeddingQueryService;
import com.ticket.agent.repository.KnowledgeRepository;
import com.ticket.agent.support.InMemoryAgentKvStore;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.ai.document.Document;
import org.springframework.ai.embedding.Embedding;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.embedding.EmbeddingRequest;
import org.springframework.ai.embedding.EmbeddingResponse;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.Executors;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 检索降级链路：ES 检索异常时加载 Redis 当前版本快照到内存 SimpleVectorStore；
 * Redis 也不可用时返回空列表，让混合检索退化为关键词。
 */
class RuntimeKnowledgeVectorIndexDegradationTest {

    @Test
    @DisplayName("ES 故障时自动降级 Redis 快照，Redis 也故障时退化为关键词")
    void fallsBackFromEsToRedisSnapshotThenKeyword() {
        AgentAiProperties properties = new AgentAiProperties();
        properties.getKnowledge().setVersionPollIntervalMs(100L);
        KnowledgeBase knowledgeBase = new KnowledgeBase();
        knowledgeBase.load();
        List<StoredKnowledgeChunk> chunks = syntheticChunks();
        KnowledgeVersion version = new KnowledgeVersion(5L, 5, KnowledgeVersionStatus.ACTIVE, "测试",
                chunks.size(),
                "local", "test-model", 2, 1L, LocalDateTime.now(), LocalDateTime.now());
        KnowledgeVersionManager manager = new KnowledgeVersionManager(new SingleVersionRepository(version, chunks),
                knowledgeBase, properties);
        manager.initialize();

        EmbeddingModel embedding = fixedEmbedding();
        InMemoryAgentKvStore kvStore = new InMemoryAgentKvStore();
        KnowledgeSnapshotStore snapshotStore = new KnowledgeSnapshotStore(kvStore, properties, new ObjectMapper());
        assertThat(snapshotStore.save(new KnowledgeSnapshot(5L, 5, "local", "test-model", 2, chunks))).
                isTrue();
        ElasticsearchKnowledgeStore failingEs = new ElasticsearchKnowledgeStore(new AgentAiProperties()) {
            @Override
            public boolean isEnabled() {
                return true;
            }

            @Override
            public List<KnowledgeVectorSearcher.VectorHit> search(String index, List<Float> queryVector, int topK,
                                                                 double minSimilarity) {
                throw new IllegalStateException("ES 节点全部不可用");
            }
        };

        RuntimeKnowledgeVectorIndex index = new RuntimeKnowledgeVectorIndex(manager, knowledgeBase, embedding,
                queryService(embedding, properties), properties, failingEs, snapshotStore, new ObjectMapper());
        List<KnowledgeVectorSearcher.VectorHit> hits = index.search("退票手续费", 3);

        assertThat(hits).singleElement().satisfies(hit -> {
            assertThat(hit.chunk().title()).isEqualTo("退票时间与手续费");
            assertThat(hit.similarity()).isGreaterThan(0.99);
        });

        // Redis 也故障：不抛异常、返回空列表，HybridRetriever 会自然退化为关键词结果
        kvStore.setAvailable(false);
        RuntimeKnowledgeVectorIndex noCacheIndex = new RuntimeKnowledgeVectorIndex(manager, knowledgeBase, embedding,
                queryService(embedding, properties), properties, failingEs, snapshotStore, new ObjectMapper());
        assertThat(noCacheIndex.search("退票手续费", 3)).isEmpty();
    }

    private EmbeddingModel fixedEmbedding() {
        return new EmbeddingModel() {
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
    }

    private ResilientEmbeddingQueryService queryService(EmbeddingModel embedding, AgentAiProperties properties) {
        return new ResilientEmbeddingQueryService(embedding, properties,
                Executors.newVirtualThreadPerTaskExecutor());
    }

    /** 1500 条合成片段验证容量场景下 Redis 快照降级仍可用；目标片段向量与查询一致 */
    private List<StoredKnowledgeChunk> syntheticChunks() {
        List<StoredKnowledgeChunk> chunks = new ArrayList<>(1500);
        for (int i = 0; i < 1500; i++) {
            boolean target = i == 1234;
            chunks.add(new StoredKnowledgeChunk((long) i + 1, 5L, 10L, i,
                    target ? "退票时间与手续费" : "合成容量片段-" + i,
                    target ? "开演前 7 天以上不收取手续费" : "仅用于容量降级测试的合成片段 " + i,
                    target ? "退票" : "容量测试", target ? "refund-rules.md" : "synthetic-capacity.md",
                    "hash-" + i, target ? List.of(1f, 0f) : List.of(0f, 1f)));
        }
        return chunks;
    }

    /** 只读假仓储：返回固定 active 版本与片段 */
    private static final class SingleVersionRepository implements KnowledgeRepository {

        private final KnowledgeVersion version;

        private final List<StoredKnowledgeChunk> chunks;

        private SingleVersionRepository(KnowledgeVersion version, List<StoredKnowledgeChunk> chunks) {
            this.version = version;
            this.chunks = List.copyOf(chunks);
        }

        @Override
        public List<KnowledgeVersion> listVersions() {
            return List.of(version);
        }

        @Override
        public Optional<KnowledgeVersion> findVersion(Long id) {
            return Optional.of(version);
        }

        @Override
        public Optional<KnowledgeVersion> findActiveVersion() {
            return Optional.of(version);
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
