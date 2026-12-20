package com.ticket.agent.infrastructure.rag;

import com.ticket.agent.domain.model.KnowledgeChunk;
import com.ticket.agent.infrastructure.config.AgentAiProperties;
import com.ticket.agent.infrastructure.rag.rerank.CrossEncoderReranker;
import com.ticket.agent.infrastructure.rag.rerank.OnnxCrossEncoderReranker;
import com.ticket.agent.infrastructure.rag.rerank.OnnxCrossEncoderSettings;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.nio.file.Path;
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
 *     <li><b>重排</b>：默认用本地 cross-encoder 对启发式候选精排；模型缺失/加载/推理失败时回退
 *     「查询词覆盖率 + 标题命中 + 向量相似度」启发式排序；</li>
 *     <li><b>降级</b>：向量索引不可用 / version=1 / embedding 异常时自动退回纯关键词，返回结果结构不变。</li>
 * </ol>
 */
@Service
public class HybridRetriever {

    private static final Logger log = LoggerFactory.getLogger(HybridRetriever.class);

    private final KnowledgeBase knowledgeBase;

    private final KnowledgeVectorSearcher vectorIndex;

    private final KnowledgeKeywordSearcher keywordSearcher;

    private final AgentAiProperties properties;

    private final CrossEncoderReranker crossEncoder;

    @Autowired
    public HybridRetriever(KnowledgeBase knowledgeBase, KnowledgeVectorSearcher vectorIndex,
                           AgentAiProperties properties) {
        this(knowledgeBase, keywordSearcherFor(knowledgeBase, vectorIndex), vectorIndex, properties,
                createCrossEncoder(properties));
    }

    public HybridRetriever(KnowledgeBase knowledgeBase, KnowledgeKeywordSearcher keywordSearcher,
                           KnowledgeVectorSearcher vectorIndex, AgentAiProperties properties) {
        this(knowledgeBase, keywordSearcher, vectorIndex, properties, createCrossEncoder(properties));
    }

    public HybridRetriever(KnowledgeBase knowledgeBase, KnowledgeKeywordSearcher keywordSearcher,
                           KnowledgeVectorSearcher vectorIndex, AgentAiProperties properties,
                           CrossEncoderReranker crossEncoder) {
        this.knowledgeBase = knowledgeBase;
        this.keywordSearcher = keywordSearcher;
        this.vectorIndex = vectorIndex;
        this.properties = properties;
        this.crossEncoder = crossEncoder;
    }

    private static KnowledgeKeywordSearcher keywordSearcherFor(KnowledgeBase knowledgeBase,
                                                               KnowledgeVectorSearcher vectorIndex) {
        return vectorIndex instanceof KnowledgeKeywordSearcher keywordSearcher
                ? keywordSearcher : (query, limit) -> knowledgeBase.retrieve(query, limit);
    }

    private static CrossEncoderReranker createCrossEncoder(AgentAiProperties properties) {
        AgentAiProperties.CrossEncoderSpec spec = properties.getRag().getCrossEncoder();
        if (!spec.isEnabled()) {
            log.debug("cross-encoder 未启用，使用启发式重排");
            return null;
        }
        if (!StringUtils.hasText(spec.getModelPath()) || !StringUtils.hasText(spec.getTokenizerPath())) {
            log.warn("cross-encoder 已启用但模型路径为空，已降级为启发式重排（服务可正常启动）："
                    + "model-path='{}'，tokenizer-path='{}'", spec.getModelPath(), spec.getTokenizerPath());
            return null;
        }
        try {
            OnnxCrossEncoderReranker reranker = new OnnxCrossEncoderReranker(new OnnxCrossEncoderSettings(
                    Path.of(spec.getModelPath().trim()), Path.of(spec.getTokenizerPath().trim()),
                    spec.getMaxLength(), spec.getThreadCount()));
            log.info("cross-encoder 模型加载成功，RAG 精排已启用：model={}，tokenizer={}，maxLength={}，threads={}",
                    spec.getModelPath(), spec.getTokenizerPath(), spec.getMaxLength(), spec.getThreadCount());
            return reranker;
        } catch (RuntimeException e) {
            log.warn("cross-encoder 加载失败，已降级为启发式重排（服务可正常启动）：model={}，tokenizer={}，原因：{}",
                    spec.getModelPath(), spec.getTokenizerPath(), e.getMessage());
            return null;
        }
    }

    @PreDestroy
    public void close() {
        if (crossEncoder instanceof AutoCloseable closeable) {
            try {
                closeable.close();
            } catch (Exception e) {
                log.warn("关闭 cross-encoder 失败: {}", e.getMessage());
            }
        }
    }

    public RagResult retrieve(String query) {
        return retrieve(query, properties.getRag().getTopK());
    }

    /** 当前运行时是否真正启用了 cross-encoder（模型缺失/加载失败时为 false，走启发式重排）。 */
    public boolean isCrossEncoderActive() {
        return crossEncoder != null;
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

        List<KnowledgeChunk> keywordChunks = keywordSearcher.searchKeyword(query, candidates);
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
        List<RagResult.RetrievedChunk> result = crossEncoder == null
                ? topK(ranked, topK) : rerankWithCrossEncoder(query, ranked, topK, rag);
        log.debug("混合检索完成 query={} keywordHits={} vectorHits={} result={}",
                query, keywordChunks.size(), vectorHits.size(), result.size());
        return new RagResult(RagResult.RagMode.HYBRID, result);
    }

    private List<RagResult.RetrievedChunk> rerankWithCrossEncoder(String query,
                                                                  List<RagResult.RetrievedChunk> ranked,
                                                                  int topK,
                                                                  AgentAiProperties.RagSpec rag) {
        int limit = Math.min(ranked.size(), Math.max(topK, rag.getCrossEncoder().getMaxCandidates()));
        if (limit <= 0) {
            return List.of();
        }
        List<RagResult.RetrievedChunk> candidates = ranked.subList(0, limit);
        try {
            float[] scores = crossEncoder.scoreBatch(query, candidates.stream().
                    map(chunk -> chunk.chunk().title() + "\n" + chunk.chunk().content()).toList());
            if (scores.length != candidates.size()) {
                log.warn("cross-encoder 返回分数数 {} 与候选数 {} 不一致，回退启发式重排",
                        scores.length, candidates.size());
                return topK(ranked, topK);
            }
            List<CrossRanked> reranked = new ArrayList<>(candidates.size());
            for (int i = 0; i < candidates.size(); i++) {
                reranked.add(new CrossRanked(candidates.get(i), scores[i]));
            }
            reranked.sort(Comparator.comparingDouble(CrossRanked::score).reversed());
            return reranked.stream().limit(topK).map(CrossRanked::chunk).toList();
        } catch (RuntimeException e) {
            log.warn("cross-encoder 重排失败，回退启发式重排: {}", e.getMessage());
            return topK(ranked, topK);
        }
    }

    private List<RagResult.RetrievedChunk> topK(List<RagResult.RetrievedChunk> ranked, int topK) {
        return ranked.size() > topK ? ranked.subList(0, topK) : ranked;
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

    /** cross-encoder 只改变候选顺序，保留启发的重排分供证据门槛与 trace 展示。 */
    private record CrossRanked(RagResult.RetrievedChunk chunk, float score) {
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
