package com.ticket.agent.infrastructure.rag.rerank;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 离线单测：不加载真实模型，验证接口约定、参数校验、失败提示与上层回退语义。
 */
class OnnxCrossEncoderRerankerTest {

    @TempDir
    Path tempDir;

    @Test
    @DisplayName("确定性 fake 实现按入参顺序返回批量分数，且单条与批量口径一致")
    void fakeRerankerScoresInInputOrder() {
        CrossEncoderReranker reranker = new CharacterOverlapReranker();
        String query = "退票手续费";
        String related = "退票手续费按开演前天数收取";
        String unrelated = "账号密码重置流程";

        float[] scores = reranker.scoreBatch(query, List.of(unrelated, related));

        assertThat(scores).hasSize(2);
        assertThat(scores[0]).isLessThan(scores[1]);
        assertThat(reranker.score(query, related)).isEqualTo(scores[1]);
        assertThat(reranker.scoreBatch(query, List.of())).isEmpty();
    }

    @Test
    @DisplayName("推理失败抛 CrossEncoderException，上层捕获后可回退为原顺序")
    void upperLayerFallsBackToOriginalOrderOnFailure() {
        CrossEncoderReranker failing = new CrossEncoderReranker() {
            @Override
            public float score(String query, String document) {
                throw new CrossEncoderException("模拟模型不可用");
            }

            @Override
            public float[] scoreBatch(String query, List<String> documents) {
                throw new CrossEncoderException("模拟模型不可用");
            }
        };
        List<String> documents = List.of("原顺序一", "原顺序二");

        List<String> ranked = rerankOrFallback(failing, "查询", documents);

        assertThat(ranked).containsExactlyElementsOf(documents);
        assertThatThrownBy(() -> failing.score("查询", "文档"))
                .isInstanceOf(CrossEncoderException.class)
                .hasMessageContaining("模拟模型不可用");
    }

    @Test
    @DisplayName("模型文件缺失时构造立即失败并指出缺失路径")
    void failsFastWhenModelFileMissing() throws Exception {
        Path tokenizerPath = tempDir.resolve("tokenizer.json");
        Files.writeString(tokenizerPath, "{}");
        Path missingModel = tempDir.resolve("missing.onnx");
        OnnxCrossEncoderSettings settings = new OnnxCrossEncoderSettings(missingModel, tokenizerPath, 512, 1);

        assertThatThrownBy(() -> new OnnxCrossEncoderReranker(settings))
                .isInstanceOf(CrossEncoderException.class)
                .hasMessageContaining("模型文件不存在或不可读")
                .hasMessageContaining(missingModel.toString());
    }

    @Test
    @DisplayName("tokenizer 文件缺失时构造立即失败并指出缺失路径")
    void failsFastWhenTokenizerFileMissing() throws Exception {
        Path modelPath = tempDir.resolve("model.onnx");
        Files.writeString(modelPath, "");
        Path missingTokenizer = tempDir.resolve("missing-tokenizer.json");
        OnnxCrossEncoderSettings settings = new OnnxCrossEncoderSettings(modelPath, missingTokenizer, 512, 1);

        assertThatThrownBy(() -> new OnnxCrossEncoderReranker(settings))
                .isInstanceOf(CrossEncoderException.class)
                .hasMessageContaining("tokenizer 文件不存在或不可读")
                .hasMessageContaining(missingTokenizer.toString());
    }

    @Test
    @DisplayName("非法的 maxLength 与 threadCount 在配置阶段被拒绝")
    void rejectsInvalidSettings() {
        Path modelPath = Path.of("model.onnx");
        Path tokenizerPath = Path.of("tokenizer.json");

        assertThatThrownBy(() -> new OnnxCrossEncoderSettings(modelPath, tokenizerPath, 3, 1))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("maxLength");
        assertThatThrownBy(() -> new OnnxCrossEncoderSettings(modelPath, tokenizerPath, 512, 0))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("threadCount");
    }

    private static List<String> rerankOrFallback(CrossEncoderReranker reranker, String query,
                                                 List<String> documents) {
        try {
            float[] scores = reranker.scoreBatch(query, documents);
            return IntStream.range(0, documents.size())
                    .boxed()
                    .sorted(Comparator.comparingDouble((Integer index) -> scores[index]).reversed())
                    .map(documents::get)
                    .toList();
        } catch (CrossEncoderException e) {
            return documents;
        }
    }

    /** 离线确定性实现：按查询字符在文档中的命中数打分，仅用于验证接口调用约定。 */
    private static final class CharacterOverlapReranker implements CrossEncoderReranker {

        @Override
        public float score(String query, String document) {
            return (float) query.codePoints().filter(codePoint -> document.indexOf(codePoint) >= 0).count();
        }

        @Override
        public float[] scoreBatch(String query, List<String> documents) {
            float[] scores = new float[documents.size()];
            for (int i = 0; i < documents.size(); i++) {
                scores[i] = score(query, documents.get(i));
            }
            return scores;
        }
    }
}
