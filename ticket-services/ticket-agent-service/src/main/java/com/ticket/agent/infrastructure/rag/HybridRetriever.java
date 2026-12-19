package com.ticket.agent.infrastructure.rag;

import com.ticket.agent.domain.model.KnowledgeChunk;
import com.ticket.agent.infrastructure.config.AgentAiProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * 混合检索（RAG v2）：向量召回 + 关键词召回 → RRF 融合 → 重排。
 * <ol>
 *     <li><b>双路召回</b>：向量路按余弦相似度，关键词路按 BM25；两路各取 topK × candidateMultiplier 个候选；</li>
 *     <li><b>RRF 融合</b>：{@code score = Σ 1 / (k + rank)}，只依赖名次、不依赖两路分数量纲，避免手工调权重；</li>
 *     <li><b>重排</b>：用「查询词覆盖率 + 标题命中 + 向量相似度」做加权，惩罚只命中一个泛词的片段；</li>
 *     <li><b>降级</b>：向量索引不可用 / version=1 / embedding 异常时自动退回纯关键词，返回结果结构不变。</li>
 * </ol>
 */
@Service
public class HybridRetriever {

    private static final Logger log = LoggerFactory.getLogger(HybridRetriever.class);

    private final KnowledgeBase knowledgeBase;

    private final KnowledgeVectorSearcher vectorIndex;

    private final AgentAiProperties properties;

    public HybridRetriever(KnowledgeBase knowledgeBase, KnowledgeVectorSearcher vectorIndex,
                           AgentAiProperties properties) {
        this.knowledgeBase = knowledgeBase;
        this.vectorIndex = vectorIndex;
        this.properties = properties;
    }

    public RagResult retrieve(String query) {
        return retrieve(query, properties.getRag().getTopK());
    }

    /**
     * 指定召回条数的重载：离线评测要按 k 计算 Recall@k，而 k 与线上配置的 top-k 不是一回事，
     * 不能为了换 k 去改全局配置。主链路仍然走 {@link #retrieve(String)}，行为不变。
     */
    public RagResult retrieve(String query, int topKOverride) {
        AgentAiProperties.RagSpec rag = properties.getRag();
        int topK = Math.max(1, topKOverride);
        int candidates = Math.max(topK, topK * Math.max(1, rag.getCandidateMultiplier()));
        if (query == null || query.isBlank()) {
            return new RagResult(RagResult.RagMode.KEYWORD, List.of());
        }

        List<KnowledgeChunk> keywordChunks = knowledgeBase.retrieve(query, candidates);
        if (rag.getVersion() < 2 || !vectorIndex.isReady()) {
            return new RagResult(RagResult.RagMode.KEYWORD, keywordOnly(query, keywordChunks, topK));
        }

        List<KnowledgeVectorSearcher.VectorHit> vectorHits = vectorIndex.search(query, candidates);
        if (vectorHits.isEmpty() && keywordChunks.isEmpty()) {
            return new RagResult(RagResult.RagMode.HYBRID, List.of());
        }
        if (vectorHits.isEmpty()) {
            // 向量路无命中或向量索引故障时只返回关键词结果，模式如实标注 KEYWORD，
            // 让拒答门槛按关键词/降级口径评估，而不是拿向量门槛误拒所有查询
            return new RagResult(RagResult.RagMode.KEYWORD, keywordOnly(query, keywordChunks, topK));
        }

        Map<String, Candidate> fused = fuse(rag, keywordChunks, vectorHits);
        Set<String> queryTerms = QueryTerms.of(query);
        List<RagResult.RetrievedChunk> ranked = new ArrayList<>(fused.size());
        for (Candidate candidate : fused.values()) {
            double coverage = coverage(queryTerms, candidate.chunk);
            double titleHit = titleHit(queryTerms, candidate.chunk) ? 1D : 0D;
            double score = rag.isRerank()
                    ? rag.getCoverageWeight() * coverage
                      + rag.getTitleWeight() * titleHit
                      + rag.getVectorWeight() * candidate.vectorSimilarity
                    : candidate.rrfScore;
            ranked.add(new RagResult.RetrievedChunk(candidate.chunk, score, coverage,
                    candidate.vectorSimilarity, candidate.rrfScore));
        }
        ranked.sort(Comparator.comparingDouble(RagResult.RetrievedChunk::score).reversed());
        List<RagResult.RetrievedChunk> result = ranked.size() > topK ? ranked.subList(0, topK) : ranked;
        log.debug("混合检索完成 query={} keywordHits={} vectorHits={} result={}",
                query, keywordChunks.size(), vectorHits.size(), result.size());
        return new RagResult(RagResult.RagMode.HYBRID, result);
    }

    private List<RagResult.RetrievedChunk> keywordOnly(String query, List<KnowledgeChunk> chunks, int topK) {
        AgentAiProperties.RagSpec rag = properties.getRag();
        Set<String> queryTerms = QueryTerms.of(query);
        List<RagResult.RetrievedChunk> result = new ArrayList<>(Math.min(topK, chunks.size()));
        for (KnowledgeChunk chunk : chunks) {
            if (result.size() >= topK) {
                break;
            }
            double coverage = coverage(queryTerms, chunk);
            double titleHit = titleHit(queryTerms, chunk) ? 1D : 0D;
            // 关键词降级也计算覆盖率与排序分，拒答门槛才能在同一口径下判断证据是否充分
            double score = rag.getCoverageWeight() * coverage + rag.getTitleWeight() * titleHit;
            result.add(new RagResult.RetrievedChunk(chunk, score, coverage, 0D, 0D));
        }
        return result;
    }

    /** RRF 融合：同一片段在两路中的名次越靠前，融合分越高 */
    private Map<String, Candidate> fuse(AgentAiProperties.RagSpec rag, List<KnowledgeChunk> keywordChunks,
                                        List<KnowledgeVectorSearcher.VectorHit> vectorHits) {
        int k = Math.max(1, rag.getRrfK());
        Map<String, Candidate> fused = new LinkedHashMap<>();
        for (int i = 0; i < keywordChunks.size(); i++) {
            KnowledgeChunk chunk = keywordChunks.get(i);
            Candidate candidate = fused.computeIfAbsent(keyOf(chunk), key -> new Candidate(chunk));
            candidate.rrfScore += 1D / (k + i + 1L);
        }
        for (int i = 0; i < vectorHits.size(); i++) {
            KnowledgeVectorSearcher.VectorHit hit = vectorHits.get(i);
            Candidate candidate = fused.computeIfAbsent(keyOf(hit.chunk()), key -> new Candidate(hit.chunk()));
            candidate.rrfScore += 1D / (k + i + 1L);
            candidate.vectorSimilarity = Math.max(candidate.vectorSimilarity, hit.similarity());
        }
        return fused;
    }

    private String keyOf(KnowledgeChunk chunk) {
        return chunk.source() + "#" + chunk.title();
    }

    private double coverage(Set<String> queryTerms, KnowledgeChunk chunk) {
        if (queryTerms.isEmpty()) {
            return 0D;
        }
        String text = (chunk.title() + "\n" + chunk.content()).toLowerCase();
        long matched = queryTerms.stream().filter(text::contains).count();
        return (double) matched / queryTerms.size();
    }

    private boolean titleHit(Set<String> queryTerms, KnowledgeChunk chunk) {
        String title = Objects.toString(chunk.title(), "").toLowerCase();
        return queryTerms.stream().anyMatch(title::contains);
    }

    private static final class Candidate {

        private final KnowledgeChunk chunk;

        private double rrfScore;

        private double vectorSimilarity;

        private Candidate(KnowledgeChunk chunk) {
            this.chunk = chunk;
        }
    }

    /** 查询词切分：中文 2-gram + 英文/数字单词，去重后用于覆盖率计算 */
    static final class QueryTerms {

        private static final int MIN_WORD_LENGTH = 2;

        private QueryTerms() {
        }

        static Set<String> of(String query) {
            String normalized = query.toLowerCase();
            Set<String> terms = new LinkedHashSet<>();
            for (String word : normalized.split("[^\\p{IsHan}a-z0-9]+")) {
                if (word.length() >= MIN_WORD_LENGTH) {
                    terms.add(word);
                }
            }
            for (int i = 0; i + 1 < normalized.length(); i++) {
                char first = normalized.charAt(i);
                char second = normalized.charAt(i + 1);
                if (isHan(first) && isHan(second)) {
                    terms.add(normalized.substring(i, i + 2));
                }
            }
            return terms;
        }

        private static boolean isHan(char value) {
            return value >= '\u4e00' && value <= '\u9fa5';
        }
    }
}
