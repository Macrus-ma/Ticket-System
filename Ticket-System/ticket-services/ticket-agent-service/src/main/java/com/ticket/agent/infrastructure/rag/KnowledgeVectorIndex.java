package com.ticket.agent.infrastructure.rag;

import com.ticket.agent.domain.model.KnowledgeChunk;
import com.ticket.agent.infrastructure.config.AgentAiProperties;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.document.Document;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 规则知识库的向量索引。
 * <p>
 * 启动时把 {@link KnowledgeBase} 里的全部片段写成 Spring AI {@link Document} 灌入 {@link VectorStore}
 * （SimpleVectorStore，进程内内存），检索时按余弦相似度召回。
 * 索引为空或 embedding 抛异常时返回空列表，由混合检索自然退化为纯关键词。
 * </p>
 */
@Component
public class KnowledgeVectorIndex {

    private static final Logger log = LoggerFactory.getLogger(KnowledgeVectorIndex.class);

    private static final String META_TITLE = "title";

    private static final String META_SOURCE = "source";

    private static final String META_KEYWORDS = "keywords";

    private final KnowledgeBase knowledgeBase;

    private final VectorStore vectorStore;

    private final AgentAiProperties properties;

    private volatile boolean ready;

    public KnowledgeVectorIndex(KnowledgeBase knowledgeBase, VectorStore vectorStore,
                                AgentAiProperties properties) {
        this.knowledgeBase = knowledgeBase;
        this.vectorStore = vectorStore;
        this.properties = properties;
    }

    @PostConstruct
    public void buildIndex() {
        List<KnowledgeChunk> chunks = knowledgeBase.allChunks();
        if (chunks.isEmpty()) {
            log.warn("规则知识库为空，向量索引未构建");
            return;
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
            vectorStore.add(documents);
            ready = true;
            log.info("向量索引构建完成，片段数 {}", documents.size());
        } catch (RuntimeException e) {
            ready = false;
            log.warn("向量索引构建失败，RAG 将退化为关键词检索", e);
        }
    }

    public boolean isReady() {
        return ready;
    }

    /**
     * 按向量相似度召回 TopK 片段。
     *
     * @return 命中的片段与相似度（1 - 距离），按相似度降序
     */
    public List<VectorHit> search(String query, int topK) {
        if (!ready || query == null || query.isBlank()) {
            return List.of();
        }
        try {
            SearchRequest request = SearchRequest.builder()
                    .query(query)
                    .topK(Math.max(1, topK))
                    .similarityThreshold(properties.getRag().getSimilarityThreshold())
                    .build();
            List<Document> documents = vectorStore.similaritySearch(request);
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
            log.warn("向量检索失败，本次退化为关键词检索", e);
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

    /** 向量召回结果 */
    public record VectorHit(KnowledgeChunk chunk, double similarity) {
    }
}
