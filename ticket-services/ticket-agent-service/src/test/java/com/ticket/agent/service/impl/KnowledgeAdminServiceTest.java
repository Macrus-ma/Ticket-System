package com.ticket.agent.service.impl;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ticket.agent.config.AgentAiProperties;
import com.ticket.agent.dto.KnowledgeDraftRequest;
import com.ticket.agent.entity.KnowledgeDocument;
import com.ticket.agent.entity.KnowledgeVersion;
import com.ticket.agent.entity.StoredKnowledgeChunk;
import com.ticket.agent.enums.KnowledgeVersionStatus;
import com.ticket.agent.rag.ElasticsearchKnowledgeStore;
import com.ticket.agent.rag.KnowledgeBase;
import com.ticket.agent.rag.KnowledgeIndexPublisher;
import com.ticket.agent.rag.KnowledgeSnapshotStore;
import com.ticket.agent.rag.KnowledgeVersionManager;
import com.ticket.agent.rag.embedding.ResilientEmbeddingQueryService;
import com.ticket.agent.repository.KnowledgeRepository;
import com.ticket.agent.support.InMemoryAgentKvStore;
import com.ticket.agent.vo.KnowledgeIndexResponse;
import com.ticket.agent.vo.KnowledgeVersionResponse;
import com.ticket.common.core.context.CurrentUser;
import com.ticket.common.core.context.UserContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.ai.document.Document;
import org.springframework.ai.embedding.Embedding;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.embedding.EmbeddingRequest;
import org.springframework.ai.embedding.EmbeddingResponse;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 版本管理用例单测：草稿 → 发布 → 新版本发布 → 回滚复用持久化向量，不连数据库/ES/Redis。
 */
class KnowledgeAdminServiceTest {

    private final InMemoryRepository repository = new InMemoryRepository();

    private final CountingEmbeddingModel embedding = new CountingEmbeddingModel();

    private InMemoryAgentKvStore kvStore;

    private KnowledgeAdminServiceImpl service;

    private KnowledgeVersionManager manager;

    @BeforeEach
    void setUp() {
        UserContext.set(new CurrentUser(1L, "ADMIN", "trace-test", "session-test"));
        AgentAiProperties properties = new AgentAiProperties();
        properties.getEmbedding().setProvider("local");
        KnowledgeBase knowledgeBase = new KnowledgeBase();
        knowledgeBase.load();
        kvStore = new InMemoryAgentKvStore();
        KnowledgeSnapshotStore snapshotStore = new KnowledgeSnapshotStore(kvStore, properties, new ObjectMapper());
        KnowledgeIndexPublisher publisher = new KnowledgeIndexPublisher(
                new ElasticsearchKnowledgeStore(new AgentAiProperties()), snapshotStore, properties);
        KnowledgeActivationService activationService = new KnowledgeActivationService(repository);
        manager = new KnowledgeVersionManager(repository, knowledgeBase, properties);
        manager.initialize();
        ResilientEmbeddingQueryService embeddingQueryService = new ResilientEmbeddingQueryService(
                embedding, properties, Executors.newVirtualThreadPerTaskExecutor());
        service = new KnowledgeAdminServiceImpl(repository, knowledgeBase, manager, publisher, activationService,
                embeddingQueryService, properties);
    }

    @AfterEach
    void tearDown() {
        UserContext.clear();
    }

    @Test
    @DisplayName("草稿发布后原子切换 active，新版本发布使旧版本退役")
    void publishesDraftAndSwitchesActiveVersion() {
        KnowledgeVersionResponse first = service.createDraft(draft("第一版", "第一版退票规则内容"));
        assertThat(first.status()).isEqualTo("DRAFT");
        assertThat(first.chunkCount()).isEqualTo(1);

        KnowledgeIndexResponse published = service.publish(first.id());
        assertThat(published.version().active()).isTrue();
        assertThat(published.version().status()).isEqualTo("ACTIVE");
        assertThat(published.version().embeddingDimensions()).isEqualTo(2);
        assertThat(published.redisSnapshot()).isTrue();
        assertThat(kvStore.get("ticket:agent:knowledge:snapshot:" + first.id())).isPresent();
        assertThat(manager.current().versionId()).isEqualTo(first.id());

        KnowledgeVersionResponse second = service.createDraft(draft("第二版", "第二版订票规则内容"));
        service.publish(second.id());

        assertThat(service.status().activeVersion().id()).isEqualTo(second.id());
        assertThat(service.listVersions()).extracting(KnowledgeVersionResponse::status).
                containsExactly("ACTIVE", "RETIRED");
        assertThat(manager.current().versionId()).isEqualTo(second.id());
    }

    @Test
    @DisplayName("回滚与重建索引复用 MySQL 已持久化向量，不重复调用 embedding")
    void rollbackAndReindexReusePersistedVectors() {
        KnowledgeVersionResponse first = service.createDraft(draft("第一版", "第一版退票规则内容"));
        service.publish(first.id());
        KnowledgeVersionResponse second = service.createDraft(draft("第二版", "第二版订票规则内容"));
        service.publish(second.id());
        int callsBeforeRollback = embedding.batchCalls.get();

        KnowledgeIndexResponse rollback = service.rollback(first.id());

        assertThat(rollback.version().id()).isEqualTo(first.id());
        assertThat(rollback.version().active()).isTrue();
        assertThat(rollback.redisSnapshot()).isTrue();
        assertThat(embedding.batchCalls.get()).isEqualTo(callsBeforeRollback);
        assertThat(manager.current().versionId()).isEqualTo(first.id());
        List<StoredKnowledgeChunk> persisted = repository.findChunks(first.id());
        assertThat(persisted).singleElement().satisfies(chunk -> assertThat(chunk.embedding()).hasSize(2));

        int callsBeforeReindex = embedding.batchCalls.get();
        service.reindex(first.id(), false);
        assertThat(embedding.batchCalls.get()).isEqualTo(callsBeforeReindex);

        service.reindex(first.id(), true);
        assertThat(embedding.batchCalls.get()).isEqualTo(callsBeforeReindex + 1);
    }

    private KnowledgeDraftRequest draft(String description, String content) {
        return new KnowledgeDraftRequest(description, List.of(
                new KnowledgeDraftRequest.DocumentUpload("doc.md", "规则文档",
                        "## " + description + "\n\n" + content + "，用于测试知识库版本发布与回滚。")));
    }

    /** 向量值只需可区分且固定维度，便于断言维度与复用 */
    private static final class CountingEmbeddingModel implements EmbeddingModel {

        private final AtomicInteger batchCalls = new AtomicInteger();

        @Override
        public EmbeddingResponse call(EmbeddingRequest request) {
            List<Embedding> embeddings = new ArrayList<>();
            for (int i = 0; i < request.getInstructions().size(); i++) {
                embeddings.add(new Embedding(vector(request.getInstructions().get(i)), i));
            }
            return new EmbeddingResponse(embeddings);
        }

        @Override
        public float[] embed(Document document) {
            return vector(document.getText());
        }

        @Override
        public float[] embed(String text) {
            return vector(text);
        }

        @Override
        public List<float[]> embed(List<String> texts) {
            batchCalls.incrementAndGet();
            return texts.stream().map(this::vector).toList();
        }

        private float[] vector(String text) {
            float seed = Math.abs(text == null ? 1 : text.hashCode() % 97) + 1f;
            return new float[]{1f, seed};
        }
    }

    /** 内存仓储：模拟表语义，不启动 MyBatis/MySQL */
    private static final class InMemoryRepository implements KnowledgeRepository {

        private final Map<Long, KnowledgeVersion> versions = new HashMap<>();

        private final Map<Long, List<KnowledgeDocument>> documents = new HashMap<>();

        private final Map<Long, List<StoredKnowledgeChunk>> chunks = new HashMap<>();

        private long sequence = 1L;

        @Override
        public List<KnowledgeVersion> listVersions() {
            return versions.values().stream().
                    sorted(Comparator.comparingInt(KnowledgeVersion::versionNo).reversed()).toList();
        }

        @Override
        public Optional<KnowledgeVersion> findVersion(Long id) {
            return Optional.ofNullable(versions.get(id));
        }

        @Override
        public Optional<KnowledgeVersion> findActiveVersion() {
            return versions.values().stream().
                    filter(version -> version.status() == KnowledgeVersionStatus.ACTIVE).findFirst();
        }

        @Override
        public List<KnowledgeDocument> findDocuments(Long versionId) {
            return documents.getOrDefault(versionId, List.of());
        }

        @Override
        public List<StoredKnowledgeChunk> findChunks(Long versionId) {
            return chunks.getOrDefault(versionId, List.of());
        }

        @Override
        public int nextVersionNo() {
            return versions.values().stream().mapToInt(KnowledgeVersion::versionNo).max().orElse(0) + 1;
        }

        @Override
        public void insertVersion(KnowledgeVersion version) {
            versions.put(version.id(), new KnowledgeVersion(version.id(), version.versionNo(), version.status(),
                    version.description(), version.chunkCount(), version.embeddingProvider(),
                    version.embeddingModel(), version.embeddingDimensions(), version.createdBy(),
                    version.publishedAt(), LocalDateTime.now()));
        }

        @Override
        public void insertDocuments(List<KnowledgeDocument> newDocuments) {
            for (KnowledgeDocument document : newDocuments) {
                documents.computeIfAbsent(document.versionId(), key -> new ArrayList<>()).add(document);
            }
        }

        @Override
        public void insertChunks(List<StoredKnowledgeChunk> newChunks) {
            for (StoredKnowledgeChunk chunk : newChunks) {
                chunks.computeIfAbsent(chunk.versionId(), key -> new ArrayList<>()).add(chunk);
            }
        }

        @Override
        public void updateChunkEmbeddings(List<StoredKnowledgeChunk> updatedChunks) {
            Map<Long, StoredKnowledgeChunk> byId = new HashMap<>();
            for (StoredKnowledgeChunk chunk : updatedChunks) {
                byId.put(chunk.id(), chunk);
            }
            chunks.replaceAll((versionId, list) -> list.stream().
                    map(chunk -> byId.getOrDefault(chunk.id(), chunk)).toList());
        }

        @Override
        public void updateVersionEmbedding(KnowledgeVersion version) {
            versions.computeIfPresent(version.id(), (id, old) -> new KnowledgeVersion(old.id(), old.versionNo(),
                    old.status(), old.description(), version.chunkCount(), version.embeddingProvider(),
                    version.embeddingModel(), version.embeddingDimensions(), old.createdBy(), old.publishedAt(),
                    old.createTime()));
        }

        @Override
        public void retireActiveVersions() {
            versions.replaceAll((id, version) -> version.status() == KnowledgeVersionStatus.ACTIVE
                    ? new KnowledgeVersion(version.id(), version.versionNo(), KnowledgeVersionStatus.RETIRED,
                    version.description(), version.chunkCount(), version.embeddingProvider(),
                    version.embeddingModel(), version.embeddingDimensions(), version.createdBy(),
                    version.publishedAt(), version.createTime())
                    : version);
        }

        @Override
        public void activateVersion(Long versionId, LocalDateTime publishedAt) {
            versions.computeIfPresent(versionId, (id, version) -> new KnowledgeVersion(version.id(),
                    version.versionNo(), KnowledgeVersionStatus.ACTIVE, version.description(),
                    version.chunkCount(), version.embeddingProvider(), version.embeddingModel(),
                    version.embeddingDimensions(), version.createdBy(), publishedAt, version.createTime()));
        }
    }
}
