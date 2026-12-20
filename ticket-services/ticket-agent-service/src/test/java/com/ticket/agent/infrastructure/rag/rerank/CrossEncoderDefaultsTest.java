package com.ticket.agent.infrastructure.rag.rerank;

import com.ticket.agent.domain.model.KnowledgeChunk;
import com.ticket.agent.infrastructure.config.AgentAiProperties;
import com.ticket.agent.infrastructure.rag.HybridRetriever;
import com.ticket.agent.infrastructure.rag.KnowledgeBase;
import com.ticket.agent.infrastructure.rag.KnowledgeKeywordSearcher;
import com.ticket.agent.infrastructure.rag.KnowledgeVectorSearcher;
import com.ticket.agent.infrastructure.rag.RagResult;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 默认配置与降级回归：cross-encoder 默认开启并指向用户目录模型，
 * 模型文件缺失时检索启动与查询都不受影响，仍按启发式重排返回结果。
 */
class CrossEncoderDefaultsTest {

    @TempDir
    Path tempDir;

    @Test
    @DisplayName("默认配置开启 cross-encoder，模型与 tokenizer 指向用户目录")
    void defaultsEnableCrossEncoderUnderUserHome() {
        AgentAiProperties.CrossEncoderSpec spec = new AgentAiProperties().getRag().getCrossEncoder();
        Path modelDirectory = Path.of(System.getProperty("user.home"),
                ".ticket-models", "bge-reranker-base");

        assertThat(spec.isEnabled()).isTrue();
        assertThat(Path.of(spec.getModelPath()))
                .isEqualTo(modelDirectory.resolve("onnx").resolve("model_quantized.onnx"));
        assertThat(Path.of(spec.getTokenizerPath()))
                .isEqualTo(modelDirectory.resolve("tokenizer.json"));
    }

    @Test
    @DisplayName("模型文件缺失时告警降级，混合检索按启发式排序返回且不抛异常")
    void missingModelFallsBackToHeuristicRanking() {
        KnowledgeChunk relevant = new KnowledgeChunk("退票手续费规则",
                "退票手续费按开演前天数收取", "退票 手续费", "refund.md");
        KnowledgeChunk unrelated = new KnowledgeChunk("账号安全",
                "忘记密码时通过手机号验证码重置", "账号 密码", "account.md");
        List<KnowledgeChunk> chunks = List.of(unrelated, relevant);
        KnowledgeKeywordSearcher keywordSearcher = (query, limit) -> chunks;
        KnowledgeVectorSearcher vectorSearcher = new KnowledgeVectorSearcher() {
            @Override
            public boolean isReady() {
                return true;
            }

            @Override
            public List<VectorHit> search(String query, int topK) {
                return List.of(new VectorHit(unrelated, 0.5), new VectorHit(relevant, 0.2));
            }
        };
        AgentAiProperties properties = new AgentAiProperties();
        AgentAiProperties.CrossEncoderSpec spec = properties.getRag().getCrossEncoder();
        spec.setModelPath(tempDir.resolve("missing-model.onnx").toString());
        spec.setTokenizerPath(tempDir.resolve("missing-tokenizer.json").toString());
        HybridRetriever retriever = new HybridRetriever(new KnowledgeBase(), keywordSearcher, vectorSearcher,
                properties);
        try {
            RagResult result = retriever.retrieve("演出当天退票手续费怎么收？");

            assertThat(result.mode()).isEqualTo(RagResult.RagMode.HYBRID);
            assertThat(result.chunks()).isNotEmpty();
            assertThat(result.chunks().get(0).chunk()).isEqualTo(relevant);
        } finally {
            retriever.close();
        }
    }
}
