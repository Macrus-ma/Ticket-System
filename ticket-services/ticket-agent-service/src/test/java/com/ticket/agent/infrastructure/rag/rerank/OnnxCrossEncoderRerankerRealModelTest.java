package com.ticket.agent.infrastructure.rag.rerank;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * 真实模型测试（需要本机预先下载模型，缺少模型文件时自动跳过，不阻塞普通构建）。
 * <p>
 * 模型目录优先取系统属性 {@code ticket.reranker.model-dir}，其次环境变量
 * {@code TICKET_RERANKER_MODEL_DIR}，都未配置时回退到 {@code ${user.home}/.ticket-models/bge-reranker-base}。
 * 模型来源：https://huggingface.co/onnx-community/bge-reranker-base-ONNX（量化版 onnx/model_quantized.onnx + tokenizer.json）。
 * </p>
 */
class OnnxCrossEncoderRerankerRealModelTest {

    private static final String MODEL_FILE = "onnx/model_quantized.onnx";

    private static final String TOKENIZER_FILE = "tokenizer.json";

    @Test
    @DisplayName("真实 bge-reranker-base 对中文相关文档打分高于无关文档，且批量与单条一致")
    void scoresRelevantDocumentHigherThanIrrelevant() throws Exception {
        Path modelDirectory = resolveModelDirectory();
        Path modelPath = modelDirectory.resolve(MODEL_FILE);
        Path tokenizerPath = modelDirectory.resolve(TOKENIZER_FILE);
        assumeTrue(Files.isRegularFile(modelPath) && Files.isRegularFile(tokenizerPath),
                "未找到本地 reranker 模型，跳过真实模型测试；可通过 -Dticket.reranker.model-dir=... 或 "
                        + "TICKET_RERANKER_MODEL_DIR 指定目录：" + modelDirectory);

        long loadStart = System.nanoTime();
        OnnxCrossEncoderReranker reranker = new OnnxCrossEncoderReranker(
                new OnnxCrossEncoderSettings(modelPath, tokenizerPath, 512, 2));
        long loadMillis = (System.nanoTime() - loadStart) / 1_000_000L;
        try {
            String query = "演出当天退票手续费怎么收？";
            String related = "退票规则：演出开始前 7 天以上申请退票不收取手续费；开演前 1 至 7 天收取票面价格 10% 的手续费；演出开始后不支持退票。";
            String unrelated = "账号安全：忘记登录密码时，可以在登录页点击“忘记密码”，通过绑定手机号验证码重置密码。";

            // 预热一次，排除首次推理的 JIT/内存分配抖动，再分别计时单条与批量
            reranker.score(query, related);

            long singleStart = System.nanoTime();
            float relatedScore = reranker.score(query, related);
            long singleMillis = (System.nanoTime() - singleStart) / 1_000_000L;

            float unrelatedScore = reranker.score(query, unrelated);

            long batchStart = System.nanoTime();
            float[] batchScores = reranker.scoreBatch(query, List.of(related, unrelated));
            long batchMillis = (System.nanoTime() - batchStart) / 1_000_000L;

            System.out.printf(Locale.ROOT,
                    "[reranker-real] model=%s (%.1f MB), tokenizer=%s (%.1f MB), load=%d ms, "
                            + "single=%d ms, batch(2 docs)=%d ms%n",
                    modelPath, Files.size(modelPath) / 1024D / 1024D,
                    tokenizerPath, Files.size(tokenizerPath) / 1024D / 1024D,
                    loadMillis, singleMillis, batchMillis);
            System.out.printf(Locale.ROOT,
                    "[reranker-real] single: related=%.4f, unrelated=%.4f; batch: related=%.4f, unrelated=%.4f%n",
                    relatedScore, unrelatedScore, batchScores[0], batchScores[1]);

            assertThat(Float.isFinite(relatedScore)).isTrue();
            assertThat(Float.isFinite(unrelatedScore)).isTrue();
            assertThat(relatedScore).isGreaterThan(unrelatedScore);
            assertThat(batchScores).hasSize(2);
            assertThat(batchScores[0]).isGreaterThan(batchScores[1]);
            // 批量与单条只差 padding 与量化矩阵计算路径，分数应基本一致（实测差异约 0.03）
            assertThat(Math.abs(batchScores[0] - relatedScore)).isLessThan(1e-1f);
            assertThat(Math.abs(batchScores[1] - unrelatedScore)).isLessThan(1e-1f);
        } finally {
            reranker.close();
        }
    }

    private static Path resolveModelDirectory() {
        String configured = System.getProperty("ticket.reranker.model-dir");
        if (configured == null || configured.isBlank()) {
            configured = System.getenv("TICKET_RERANKER_MODEL_DIR");
        }
        if (configured != null && !configured.isBlank()) {
            return Path.of(configured.trim());
        }
        return Path.of(System.getProperty("user.home"), ".ticket-models", "bge-reranker-base");
    }
}
