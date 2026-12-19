package com.ticket.agent.application.guard;

import com.ticket.agent.domain.model.KnowledgeChunk;
import com.ticket.agent.infrastructure.config.AgentAiProperties;
import com.ticket.agent.infrastructure.rag.RagResult;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class EvidenceGateTest {

    private static final KnowledgeChunk CHUNK = new KnowledgeChunk("退票时间与手续费", "开演前 7 天以上不收取手续费",
            "退票", "refund-rules.md");

    @Test
    @DisplayName("证据充分时放行并返回观测值")
    void passesWhenEvidenceIsSufficient() {
        AgentAiProperties properties = semanticProperties();
        EvidenceGate gate = new EvidenceGate(properties);
        EvidenceGate.GateResult result = gate.evaluate(hybrid(0.8, 0.7, 0.6));

        assertThat(result.allowed()).isTrue();
        assertThat(result.reason()).isEqualTo("PASS");
        assertThat(result.evidenceCount()).isEqualTo(1);
        assertThat(result.topScore()).isEqualTo(0.8);
    }

    @Test
    @DisplayName("空证据直接拒绝，不调用模型")
    void rejectsEmptyEvidence() {
        EvidenceGate gate = new EvidenceGate(semanticProperties());
        EvidenceGate.GateResult result = gate.evaluate(new RagResult(RagResult.RagMode.KEYWORD, List.of()));

        assertThat(result.allowed()).isFalse();
        assertThat(result.reason()).isEqualTo("NO_EVIDENCE");
    }

    @Test
    @DisplayName("覆盖度、重排分、向量相似度任一低于阈值都拒绝")
    void rejectsWhenAnySignalBelowThreshold() {
        AgentAiProperties properties = semanticProperties();
        properties.getGuard().setMinCoverage(0.5);
        properties.getGuard().setMinScore(0.5);
        properties.getGuard().setMinVectorSimilarity(0.5);
        EvidenceGate gate = new EvidenceGate(properties);

        assertThat(gate.evaluate(hybrid(0.9, 0.2, 0.9)).reason()).isEqualTo("LOW_COVERAGE");
        assertThat(gate.evaluate(hybrid(0.2, 0.9, 0.9)).reason()).isEqualTo("LOW_SCORE");
        assertThat(gate.evaluate(hybrid(0.9, 0.9, 0.2)).reason()).isEqualTo("LOW_VECTOR_SIMILARITY");
    }

    @Test
    @DisplayName("关键词降级模式没有向量分，不应用向量门槛，避免离线误拒")
    void keywordFallbackIgnoresVectorThreshold() {
        AgentAiProperties properties = semanticProperties();
        properties.getGuard().setMinVectorSimilarity(0.9);
        properties.getGuard().setMinCoverage(0.2);
        properties.getGuard().setMinScore(0.2);
        EvidenceGate gate = new EvidenceGate(properties);
        RagResult keyword = new RagResult(RagResult.RagMode.KEYWORD, List.of(
                new RagResult.RetrievedChunk(CHUNK, 0.6, 0.6, 0D, 0D)));

        assertThat(gate.evaluate(keyword).allowed()).isTrue();
    }

    @Test
    @DisplayName("证据数量不足时拒绝；关闭门槛后放行")
    void respectsMinEvidenceCountAndSwitch() {
        AgentAiProperties properties = semanticProperties();
        properties.getGuard().setMinEvidenceCount(2);
        EvidenceGate gate = new EvidenceGate(properties);
        assertThat(gate.evaluate(hybrid(0.9, 0.9, 0.9)).reason()).isEqualTo("TOO_FEW_EVIDENCE");

        properties.getGuard().setEnabled(false);
        assertThat(gate.evaluate(new RagResult(RagResult.RagMode.KEYWORD, List.of())).allowed()).isTrue();
    }

    private RagResult hybrid(double score, double coverage, double vectorSimilarity) {
        return new RagResult(RagResult.RagMode.HYBRID, List.of(
                new RagResult.RetrievedChunk(CHUNK, score, coverage, vectorSimilarity, 0.01)));
    }

    private AgentAiProperties semanticProperties() {
        AgentAiProperties properties = new AgentAiProperties();
        properties.getEmbedding().setProvider("openai");
        return properties;
    }
}
