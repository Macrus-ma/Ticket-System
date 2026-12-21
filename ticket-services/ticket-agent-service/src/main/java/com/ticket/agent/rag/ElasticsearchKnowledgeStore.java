package com.ticket.agent.rag;

import co.elastic.clients.elasticsearch.ElasticsearchClient;
import co.elastic.clients.elasticsearch._types.mapping.DenseVectorSimilarity;
import co.elastic.clients.elasticsearch._types.mapping.Property;
import co.elastic.clients.elasticsearch.core.BulkRequest;
import co.elastic.clients.elasticsearch.core.SearchRequest;
import co.elastic.clients.elasticsearch.core.SearchResponse;
import co.elastic.clients.elasticsearch.core.bulk.BulkOperation;
import co.elastic.clients.elasticsearch.core.search.Hit;
import co.elastic.clients.elasticsearch.indices.CreateIndexRequest;
import co.elastic.clients.json.jackson.JacksonJsonpMapper;
import co.elastic.clients.transport.rest5_client.Rest5ClientTransport;
import co.elastic.clients.transport.rest5_client.low_level.Rest5Client;
import co.elastic.clients.transport.rest5_client.low_level.Rest5ClientBuilder;
import com.ticket.agent.config.AgentAiProperties;
import com.ticket.agent.entity.KnowledgeChunk;
import com.ticket.agent.entity.StoredKnowledgeChunk;
import org.apache.hc.core5.http.message.BasicHeader;
import org.apache.hc.core5.util.Timeout;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.util.StringUtils;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * ES dense_vector kNN 存储。每个知识版本一个独立索引，发布新版本时新建索引，
 * 回滚直接切回旧版本索引名；多节点 URI 交给 ES 客户端做节点轮询与故障摘除，不再引入 Nginx。
 * <p>
 * 本类不做异常兜底翻译：ES 不可用时由 {@link RuntimeKnowledgeVectorIndex} 捕获后走 Redis 快照降级，
 * 避免在这里把失败伪装成「没有命中」而跳过降级。
 * </p>
 */
public class ElasticsearchKnowledgeStore implements AutoCloseable {

    private static final Logger log = LoggerFactory.getLogger(ElasticsearchKnowledgeStore.class);

    private static final String FIELD_EMBEDDING = "embedding";

    private static final String FIELD_TITLE = "title";

    private static final String FIELD_CONTENT = "content";

    /**
     * 内置 cjk analyzer（中文按 bigram 分词），title/content 共用，保证索引与查询分词口径一致。
     * 变更 analyzer 时必须同步修改 {@link com.ticket.agent.entity.KnowledgeVersion#INDEX_MAPPING_VERSION}，
     * 让新索引名与旧 mapping 索引隔离，避免旧索引被静默复用。
     */
    public static final String ANALYZER_CJK = "cjk";

    private final boolean enabled;

    private final Rest5Client restClient;

    private final ElasticsearchClient elasticsearchClient;

    public ElasticsearchKnowledgeStore(AgentAiProperties properties) {
        AgentAiProperties.KnowledgeSpec spec = properties.getKnowledge();
        List<URI> uris = spec.getElasticsearchUris().stream().
                filter(StringUtils::hasText).map(String::trim).map(URI::create).toList();
        if (uris.isEmpty()) {
            this.enabled = false;
            this.restClient = null;
            this.elasticsearchClient = null;
            log.info("未配置 ELK/ES 地址，知识库向量主索引停用，使用 Redis 快照或关键词降级");
            return;
        }
        long timeoutMs = Math.max(500L, spec.getElasticsearchTimeoutMs());
        Rest5ClientBuilder builder = Rest5Client.builder(uris).
                setRequestConfigCallback(request -> request.
                        setResponseTimeout(Timeout.ofMilliseconds(timeoutMs))).
                setConnectionConfigCallback(connection -> connection.
                        setConnectTimeout(Timeout.ofMilliseconds(timeoutMs)));
        if (StringUtils.hasText(spec.getElasticsearchUsername())) {
            String password = StringUtils.hasText(spec.getElasticsearchPassword())
                    ? spec.getElasticsearchPassword() : "";
            String token = Base64.getEncoder().encodeToString(
                    (spec.getElasticsearchUsername() + ":" + password).getBytes(StandardCharsets.UTF_8));
            builder.setDefaultHeaders(new BasicHeader[]{new BasicHeader("Authorization", "Basic " + token)});
        }
        this.restClient = builder.build();
        this.elasticsearchClient = new ElasticsearchClient(new Rest5ClientTransport(restClient, new JacksonJsonpMapper()));
        this.enabled = true;
        log.info("知识库 ES 向量索引启用，节点数 {}", uris.size());
    }

    public boolean isEnabled() {
        return enabled;
    }

    public boolean indexExists(String index) {
        ensureEnabled();
        try {
            return elasticsearchClient.indices().exists(request -> request.index(index)).value();
        } catch (IOException e) {
            throw new UncheckedIOException("查询 ES 索引是否存在失败 index=" + index, e);
        }
    }

    public void deleteIndex(String index) {
        ensureEnabled();
        if (indexExists(index)) {
            try {
                elasticsearchClient.indices().delete(request -> request.index(index));
            } catch (IOException e) {
                throw new UncheckedIOException("删除 ES 索引失败 index=" + index, e);
            }
        }
    }

    /**
     * 重建某版本的索引：先删旧索引再建新索引，保证向量维度/映射与本次 embedding 一致。
     * 调用方保证同一版本同一时刻只被一个管理员操作；索引重建期间该版本检索会短暂失败并降级。
     */
    public void replaceIndex(String index, int dimensions, List<StoredKnowledgeChunk> chunks) {
        ensureEnabled();
        try {
            deleteIndex(index);
            createIndex(index, dimensions);
            if (chunks.isEmpty()) {
                return;
            }
            List<BulkOperation> operations = new ArrayList<>(chunks.size());
            for (StoredKnowledgeChunk chunk : chunks) {
                if (chunk.embedding().size() != dimensions) {
                    throw new IllegalStateException("知识片段向量维度与索引不一致 chunkId=" + chunk.id());
                }
                operations.add(BulkOperation.of(operation -> operation.index(item -> item.
                        index(index).
                        id(String.valueOf(chunk.id())).
                        document(toDocument(chunk)))));
            }
            BulkRequest bulk = BulkRequest.of(request -> request.operations(operations));
            var response = elasticsearchClient.bulk(bulk);
            if (response.errors()) {
                throw new IllegalStateException("ES 批量写入知识片段失败 version 索引=" + index);
            }
            elasticsearchClient.indices().refresh(request -> request.index(index));
        } catch (IOException e) {
            throw new UncheckedIOException("重建 ES 知识索引失败 index=" + index, e);
        }
    }

    public List<KnowledgeVectorSearcher.VectorHit> search(String index, List<Float> queryVector, int topK,
                                                         double minSimilarity) {
        ensureEnabled();
        int k = Math.max(1, topK);
        SearchRequest request = SearchRequest.of(search -> search.
                index(index).
                size(k).
                knn(knn -> knn.
                        field(FIELD_EMBEDDING).
                        queryVector(queryVector).
                        k(k).
                        numCandidates(Math.max(k * 10, 100))));
        SearchResponse<Map> response;
        try {
            response = elasticsearchClient.search(request, Map.class);
        } catch (IOException e) {
            throw new UncheckedIOException("ES 向量检索请求失败 index=" + index, e);
        }
        List<KnowledgeVectorSearcher.VectorHit> hits = new ArrayList<>();
        if (response.hits() == null || response.hits().hits() == null) {
            return hits;
        }
        for (Hit<Map> hit : response.hits().hits()) {
            Map<?, ?> source = hit.source();
            if (source == null) {
                continue;
            }
            double similarity = hit.score() == null ? 0D : Math.max(0D, Math.min(1D, hit.score()));
            if (similarity < minSimilarity) {
                continue;
            }
            hits.add(new KnowledgeVectorSearcher.VectorHit(toKnowledgeChunk(source), similarity));
        }
        return hits;
    }

    /**
     * 复用现有 text 映射（title/content，cjk analyzer）做 BM25 关键词检索；标题权重更高。
     * IO 异常直接抛给调用方，由运行时检索降级到内存知识库，不伪装成无命中。
     */
    public List<KnowledgeChunk> searchKeyword(String index, String query, int topK) {
        if (query == null || query.isBlank()) {
            return List.of();
        }
        ensureEnabled();
        SearchRequest request = keywordSearchRequest(index, query, topK);
        SearchResponse<Map> response;
        try {
            response = elasticsearchClient.search(request, Map.class);
        } catch (IOException e) {
            throw new UncheckedIOException("ES 关键词检索请求失败 index=" + index, e);
        }
        List<KnowledgeChunk> chunks = new ArrayList<>();
        if (response.hits() == null || response.hits().hits() == null) {
            return chunks;
        }
        for (Hit<Map> hit : response.hits().hits()) {
            Map<?, ?> source = hit.source();
            if (source == null) {
                continue;
            }
            chunks.add(toKnowledgeChunk(source));
        }
        return chunks;
    }

    public void close() {
        if (restClient != null) {
            try {
                restClient.close();
            } catch (Exception e) {
                log.debug("关闭 ES 客户端失败", e);
            }
        }
    }

    private void createIndex(String index, int dimensions) {
        CreateIndexRequest request = createIndexRequest(index, dimensions);
        try {
            elasticsearchClient.indices().create(request);
        } catch (IOException e) {
            throw new UncheckedIOException("创建 ES 知识索引失败 index=" + index, e);
        }
    }

    /** 包级可见以便离线单测校验 mapping JSON 与查询字段，无需连接真实 ES。 */
    CreateIndexRequest createIndexRequest(String index, int dimensions) {
        Property title = Property.of(property -> property.text(text -> text.analyzer(ANALYZER_CJK)));
        Property content = Property.of(property -> property.text(text -> text.analyzer(ANALYZER_CJK)));
        Property keywords = Property.of(property -> property.keyword(keyword -> keyword));
        Property source = Property.of(property -> property.keyword(keyword -> keyword));
        Property embedding = Property.of(property -> property.denseVector(vector -> vector.
                dims(dimensions).
                index(true).
                similarity(DenseVectorSimilarity.Cosine)));
        return CreateIndexRequest.of(request -> request.
                index(index).
                settings(settings -> settings.
                        numberOfShards("1").
                        numberOfReplicas("1")).
                mappings(mappings -> mappings.
                        properties(FIELD_TITLE, title).
                        properties(FIELD_CONTENT, content).
                        properties("keywords", keywords).
                        properties("source", source).
                        properties(FIELD_EMBEDDING, embedding)));
    }

    /** 包级可见以便离线单测校验关键词查询 JSON，无需连接真实 ES。 */
    SearchRequest keywordSearchRequest(String index, String query, int topK) {
        int size = Math.max(1, topK);
        return SearchRequest.of(search -> search.
                index(index).
                size(size).
                query(match -> match.multiMatch(multi -> multi.
                        query(query).
                        fields(List.of(FIELD_TITLE + "^2", FIELD_CONTENT)))));
    }

    /**
     * ES 文档转知识片段，字段缺失沿用检索链路默认值，保证 kNN 与 BM25 两条召回结果结构一致。
     */
    private KnowledgeChunk toKnowledgeChunk(Map<?, ?> source) {
        Object title = source.get(FIELD_TITLE);
        Object content = source.get(FIELD_CONTENT);
        Object keywords = source.get("keywords");
        Object sourceName = source.get("source");
        return new KnowledgeChunk(
                title == null ? "规则片段" : String.valueOf(title),
                content == null ? "" : String.valueOf(content),
                keywords == null ? "" : String.valueOf(keywords),
                sourceName == null ? "knowledge" : String.valueOf(sourceName));
    }

    private Map<String, Object> toDocument(StoredKnowledgeChunk chunk) {
        Map<String, Object> document = new LinkedHashMap<>();
        document.put(FIELD_TITLE, chunk.title());
        document.put(FIELD_CONTENT, chunk.content());
        document.put("keywords", chunk.keywords());
        document.put("source", chunk.source());
        document.put(FIELD_EMBEDDING, chunk.embedding());
        return document;
    }

    private void ensureEnabled() {
        if (!enabled) {
            throw new IllegalStateException("ES 未配置");
        }
    }
}
