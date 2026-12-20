package com.ticket.agent.infrastructure.rag;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ticket.agent.domain.model.KnowledgeChunk;
import com.ticket.agent.domain.model.StoredKnowledgeChunk;
import com.ticket.agent.infrastructure.config.AgentAiProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.document.Document;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.SimpleVectorStore;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 运行时向量检索：ES dense_vector kNN 为主，ES 不可用时读取 Redis 当前版本快照加载内存
 * {@link SimpleVectorStore} 做语义降级，Redis 也不可用时返回空列表让混合检索退化为关键词。
 * <p>
 * 关键词检索同样优先走 ES BM25（title^2 + content），ES 未启用、classpath 默认知识库或调用失败时
 * 回退到 {@link KnowledgeBase} 内存 BM25，保证 ES 故障不会让关键词路失效。
 * </p>
 * <p>
 * 尚未发布任何版本时沿用 classpath 知识库的进程内向量索引，保持原有本地开箱即用体验。
 * active 版本由 {@link KnowledgeVersionManager} 轮询决定，多实例无需重启即可在发布/回滚后切换。
 * </p>
 */
@Component
public class RuntimeKnowledgeVectorIndex implements KnowledgeVectorSearcher, KnowledgeKeywordSearcher {

    private static final Logger log = LoggerFactory.getLogger(RuntimeKnowledgeVectorIndex.class);

    private static final String META_TITLE = "title";

    private static final String META_SOURCE = "source";

    private static final String META_KEYWORDS = "keywords";

    private final KnowledgeVersionManager versionManager;

    private final KnowledgeBase knowledgeBase;

    private final EmbeddingModel embeddingModel;

    private final AgentAiProperties properties;

    private final ElasticsearchKnowledgeStore elasticsearchStore;

    private final KnowledgeSnapshotStore snapshotStore;

    private final ObjectMapper objectMapper;

    private final Map<String, SimpleVectorStore> snapshotStores = new ConcurrentHashMap<>();

    private final Map<String, SimpleVectorStore> activeMemoryStores = new ConcurrentHashMap<>();

    private volatile SimpleVectorStore classpathStore;

    public RuntimeKnowledgeVectorIndex(KnowledgeVersionManager versionManager, KnowledgeBase knowledgeBase,
                                       @Qualifier("knowledgeEmbeddingModel") EmbeddingModel embeddingModel,
                                       AgentAiProperties properties,
                                       ElasticsearchKnowledgeStore elasticsearchStore,
                                       KnowledgeSnapshotStore snapshotStore,
                                       ObjectMapper objectMapper) {
        this.versionManager = versionManager;
        this.knowledgeBase = knowledgeBase;
        this.embeddingModel = embeddingModel;
        this.properties = properties;
        this.elasticsearchStore = elasticsearchStore;
        this.snapshotStore = snapshotStore;
        this.objectMapper = objectMapper;
    }

    @Override
    public boolean isReady() {
        return !versionManager.current().chunks().isEmpty();
    }

    @Override
    public List<VectorHit> search(String query, int topK) {
        if (query == null || query.isBlank()) {
            return List.of();
        }
        KnowledgeVersionManager.ActiveKnowledge active = versionManager.current();
        if (active.classpathFallback()) {
            return searchClasspath(query, topK);
        }
        if (active.dimensions() <= 0) {
            log.warn("知识库版本缺少向量维度信息 versionId={}，退化为关键词检索", active.versionId());
            return List.of();
        }
        List<Float> queryVector;
        try {
            queryVector = floats(embeddingModel.embed(query));
        } catch (RuntimeException e) {
            log.warn("查询向量化失败，本次退化为关键词检索: {}", e.getMessage());
            return List.of();
        }
        if (queryVector.size() != active.dimensions()) {
            log.warn("查询向量维度 {} 与版本 {} 的维度 {} 不一致，请重建索引或调整 embedding 配置",
                    queryVector.size(), active.versionNo(), active.dimensions());
            return List.of();
        }
        if (memoryPreferred()) {
            return searchActiveMemory(active, query, topK);
        }
        if (elasticsearchStore.isEnabled()) {
            try {
                return elasticsearchStore.search(active.indexName(), queryVector, topK,
                        properties.getRag().getSimilarityThreshold());
            } catch (RuntimeException e) {
                log.warn("ES 向量检索失败，尝试加载 Redis 快照降级 versionId={}: {}",
                        active.versionId(), e.getMessage());
            }
        }
        return searchSnapshot(active, query, topK);
    }

    @Override
    public List<KnowledgeChunk> searchKeyword(String query, int limit) {
        if (query == null || query.isBlank()) {
            return List.of();
        }
        KnowledgeVersionManager.ActiveKnowledge active = versionManager.current();
        if (!memoryPreferred() && !active.classpathFallback() && elasticsearchStore.isEnabled()) {
            try {
                return elasticsearchStore.searchKeyword(active.indexName(), query, limit);
            } catch (RuntimeException e) {
                log.warn("ES 关键词检索失败，回退内存 BM25 versionId={}: {}", active.versionId(), e.getMessage());
            }
        }
        return knowledgeBase.retrieve(query, limit);
    }

    private boolean memoryPreferred() {
        return "memory".equalsIgnoreCase(properties.getRag().getRetrievalMode());
    }

    private List<VectorHit> searchActiveMemory(KnowledgeVersionManager.ActiveKnowledge active, String query, int topK) {
        String cacheKey = "memory:" + active.versionId() + ":" + active.dimensions() + ":" + active.embeddingModel();
        SimpleVectorStore store = activeMemoryStores.computeIfAbsent(cacheKey, key -> buildMemoryStore());
        return store == null ? List.of() : searchStore(store, query, topK);
    }

    private List<VectorHit> searchSnapshot(KnowledgeVersionManager.ActiveKnowledge active, String query, int topK) {
        String cacheKey = active.versionId() + ":" + active.dimensions() + ":" + active.embeddingModel();
        SimpleVectorStore store = snapshotStores.get(cacheKey);
        if (store == null) {
            store = loadSnapshotStore(active);
            if (store == null) {
                return List.of();
            }
            snapshotStores.put(cacheKey, store);
        }
        return searchStore(store, query, topK);
    }

    private SimpleVectorStore loadSnapshotStore(KnowledgeVersionManager.ActiveKnowledge active) {
        var snapshot = snapshotStore.find(active.versionId());
        if (snapshot.isEmpty()) {
            log.warn("Redis 中没有当前版本向量快照且 ES 不可用，退化为关键词检索 versionId={}",
                    active.versionId());
            return null;
        }
        KnowledgeSnapshot value = snapshot.get();
        if (value.dimensions() != active.dimensions() || value.chunks().isEmpty()) {
            log.warn("Redis 向量快照与 active 版本元数据不一致 versionId={} snapshotDims={} activeDims={}",
                    active.versionId(), value.dimensions(), active.dimensions());
            return null;
        }
        try {
            Map<String, Map<String, Object>> persisted = new LinkedHashMap<>();
            for (StoredKnowledgeChunk chunk : value.chunks()) {
                if (chunk.embedding().size() != active.dimensions()) {
                    log.warn("向量快照片段维度不一致 chunkId={}，放弃快照降级", chunk.id());
                    return null;
                }
                Map<String, Object> metadata = new HashMap<>();
                metadata.put(META_TITLE, chunk.title());
                metadata.put(META_SOURCE, chunk.source());
                metadata.put(META_KEYWORDS, chunk.keywords());
                Map<String, Object> content = new LinkedHashMap<>();
                content.put("id", String.valueOf(chunk.id()));
                content.put("text", chunk.content());
                content.put("metadata", metadata);
                content.put("embedding", chunk.embedding());
                persisted.put(String.valueOf(chunk.id()), content);
            }
            SimpleVectorStore store = SimpleVectorStore.builder(embeddingModel).build();
            store.load(new ByteArrayResource(objectMapper.writeValueAsBytes(persisted)));
            log.info("已从 Redis 快照加载内存向量索引 versionId={} chunks={}", active.versionId(), value.chunks().size());
            return store;
        } catch (Exception e) {
            log.warn("加载 Redis 向量快照到内存索引失败 versionId={}", active.versionId(), e);
            return null;
        }
    }

    private List<VectorHit> searchClasspath(String query, int topK) {
        SimpleVectorStore store = classpathStore;
        if (store == null) {
            synchronized (this) {
                store = classpathStore;
                if (store == null) {
                    store = buildMemoryStore();
                    if (store == null) {
                        return List.of();
                    }
                    classpathStore = store;
                }
            }
        }
        return searchStore(store, query, topK);
    }

    private SimpleVectorStore buildMemoryStore() {
        List<KnowledgeChunk> chunks = knowledgeBase.allChunks();
        if (chunks.isEmpty()) {
            return null;
        }
        try {
            List<Document> documents = new ArrayList<>(chunks.size());
            for (int i = 0; i < chunks.size(); i++) {
                KnowledgeChunk chunk = chunks.get(i);
                Map<String, Object> metadata = new HashMap<>();
                metadata.put(META_TITLE, chunk.title());
                metadata.put(META_SOURCE, chunk.source());
                metadata.put(META_KEYWORDS, chunk.keywords());
                documents.add(new Document("chunk-" + i, chunk.content(), metadata));
            }
            SimpleVectorStore store = SimpleVectorStore.builder(embeddingModel).build();
            store.add(documents);
            log.info("内存向量索引构建完成，片段数 {}", documents.size());
            return store;
        } catch (RuntimeException e) {
            log.warn("classpath 向量索引构建失败，RAG 退化为关键词检索", e);
            return null;
        }
    }

    private List<VectorHit> searchStore(SimpleVectorStore store, String query, int topK) {
        try {
            SearchRequest request = SearchRequest.builder().
                    query(query).
                    topK(Math.max(1, topK)).
                    similarityThreshold(properties.getRag().getSimilarityThreshold()).
                    build();
            List<Document> documents = store.similaritySearch(request);
            if (documents == null || documents.isEmpty()) {
                return List.of();
            }
            List<VectorHit> hits = new ArrayList<>(documents.size());
            for (Document document : documents) {
                Map<String, Object> metadata = document.getMetadata();
                KnowledgeChunk chunk = new KnowledgeChunk(
                        String.valueOf(metadata.getOrDefault(META_TITLE, "规则片段")),
                        document.getText(),
                        String.valueOf(metadata.getOrDefault(META_KEYWORDS, "")),
                        String.valueOf(metadata.getOrDefault(META_SOURCE, "knowledge")));
                hits.add(new VectorHit(chunk, similarityOf(metadata)));
            }
            return hits;
        } catch (RuntimeException e) {
            log.warn("内存向量检索失败，本次退化为关键词检索", e);
            return List.of();
        }
    }

    private double similarityOf(Map<String, Object> metadata) {
        Object distance = metadata.get("distance");
        if (distance instanceof Number number) {
            return Math.max(0D, 1D - number.doubleValue());
        }
        return 0D;
    }

    private List<Float> floats(float[] vector) {
        List<Float> values = new ArrayList<>(vector.length);
        for (float value : vector) {
            values.add(value);
        }
        return values;
    }
}
