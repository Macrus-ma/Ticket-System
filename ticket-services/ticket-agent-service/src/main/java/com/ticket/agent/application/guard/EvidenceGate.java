package com.ticket.agent.application.guard;

import com.ticket.agent.infrastructure.config.AgentAiProperties;
import com.ticket.agent.infrastructure.rag.RagResult;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.util.List;

/**
 * 检索证据门槛（纯逻辑）：在调用生成模型之前判断本轮检索片段是否足以支撑回答。
 * <p>
 * 阈值来自 41+3 题与留出集校准：覆盖度、重排分、向量相似度和证据数量任一不足就直接固定拒答，
 * 不把低质量片段交给模型，避免模型在证据缺失时编造。关键词降级模式没有向量分，
 * 因此向量相似度门槛只在混合检索模式下生效。
 * </p>
 */
@Component
@RequiredArgsConstructor
public class EvidenceGate {

    private final AgentAiProperties properties;

    public GateResult evaluate(RagResult result) {
        AgentAiProperties.GuardSpec guard = properties.getGuard();
        if (!guard.isEnabled()) {
            return new GateResult(true, "GUARD_DISABLED", 0, 0D, 0D, 0D);
        }
        List<RagResult.RetrievedChunk> chunks = result == null ? List.of() : result.chunks();
        int evidenceCount = chunks.size();
        if (evidenceCount == 0) {
            return new GateResult(false, "NO_EVIDENCE", 0, 0D, 0D, 0D);
        }
        double topScore = chunks.stream().mapToDouble(RagResult.RetrievedChunk::score).max().orElse(0D);
        double topCoverage = chunks.stream().mapToDouble(RagResult.RetrievedChunk::coverage).max().orElse(0D);
        double topVector = chunks.stream().mapToDouble(RagResult.RetrievedChunk::vectorSimilarity).max().orElse(0D);
        boolean localEmbedding = !StringUtils.hasText(properties.getEmbedding().getProvider())
                || "local".equalsIgnoreCase(properties.getEmbedding().getProvider());
        boolean hybrid = result.mode() == RagResult.RagMode.HYBRID;
        // 真实语义 embedding、本地哈希向量与关键词降级的分数分布不同，分别使用对应口径的阈值
        boolean semanticMode = hybrid && !localEmbedding;
        double minScore = semanticMode ? guard.getMinScore() : guard.getKeywordMinScore();
        double minCoverage = semanticMode ? guard.getMinCoverage() : guard.getKeywordMinCoverage();
        double minVector = semanticMode ? guard.getMinVectorSimilarity()
                : (hybrid ? guard.getLocalHashMinVectorSimilarity() : 0D);
        if (guard.getMinEvidenceCount() > 0 && evidenceCount < guard.getMinEvidenceCount()) {
            return new GateResult(false, "TOO_FEW_EVIDENCE", evidenceCount, topScore, topCoverage, topVector);
        }
        if (minCoverage > 0D && topCoverage < minCoverage) {
            return new GateResult(false, "LOW_COVERAGE", evidenceCount, topScore, topCoverage, topVector);
        }
        if (minScore > 0D && topScore < minScore) {
            return new GateResult(false, "LOW_SCORE", evidenceCount, topScore, topCoverage, topVector);
        }
        if (minVector > 0D && topVector < minVector) {
            return new GateResult(false, "LOW_VECTOR_SIMILARITY", evidenceCount, topScore, topCoverage, topVector);
        }
        return new GateResult(true, "PASS", evidenceCount, topScore, topCoverage, topVector);
    }

    /**
     * 门槛判定结果，附带用于 trace/调参的观测值。
     */
    public record GateResult(boolean allowed, String reason, int evidenceCount, double topScore,
                             double topCoverage, double topVectorSimilarity) {
    }
}
