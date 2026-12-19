package com.ticket.agent.application.eval;

import com.ticket.agent.infrastructure.config.AgentAiProperties;
import com.ticket.agent.infrastructure.rag.embedding.LocalHashEmbeddingModel;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * RAG 离线基线评测：不启动 Spring、不连数据库/Redis/模型接口，直接跑评测集。
 * <p>
 * <b>为什么要有这个测试</b>：README 里写过 Recall@3 / MRR 的数字，但那种数字如果只存在于文档里，
 * 既不可复现也无法防退化。这里把「评测集 → 检索 → 指标」固定成一次可重复执行的测试，
 * 指标同时打印到控制台并写入 {@code target/rag-eval-baseline.json}，供 {@code docs/ai-eval.md} 引用。
 * </p>
 * <p>
 * <b>口径说明</b>：embedding 用本地哈希向量（零依赖、确定性），所以这里量的是「用词重合 + BM25 + RRF 融合」
 * 的效果基线，不是语义检索的效果。换真实 embedding 后用同一个测试重跑，对比才有意义。
 * 断言只卡下限（防止改坏），不追求高值。
 * </p>
 */
class RagBaselineEvalTest {

    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

    @Test
    @DisplayName("基线指标稳定：题数 41、知识库非空、Recall/MRR/命中率不低于文档下限")
    void baselineMetricsAreStable() throws IOException {
        AgentAiProperties properties = new AgentAiProperties();
        RagEvalFixtures.Assembly assembly = RagEvalFixtures.assemble(
                new LocalHashEmbeddingModel(properties.getEmbedding().getDimensions()), properties);
        RagEvaluator evaluator = new RagEvaluator(new RagEvalDataset(), assembly.retriever());

        List<EvalReport> reports = List.of(
                evaluator.evaluate(1, 3),
                evaluator.evaluate(3, 3),
                evaluator.evaluate(5, 5));

        assertThat(reports.get(0).totalQuestions()).
                as("评测集题数应与 docs/ai-eval.md 记录的 41 题一致").
                isEqualTo(41);
        assertThat(assembly.knowledgeBase().allChunks()).
                as("规则知识库").
                isNotEmpty();

        String markdown = renderMarkdown(reports, assembly.knowledgeBase().allChunks().size());
        System.out.println(markdown);
        // best-effort 落盘：CI 里 target 目录可写时产出机器可读结果，只读环境下不影响测试结论
        try {
            Path output = Path.of("target", "rag-eval-baseline.json");
            Files.createDirectories(output.getParent());
            Files.writeString(output, renderJson(reports, assembly.knowledgeBase().allChunks().size()), StandardCharsets.UTF_8);
            System.out.println("[RAG-EVAL] 结果已写入 " + output.toAbsolutePath());
        } catch (IOException | RuntimeException e) {
            System.out.println("[RAG-EVAL] 结果落盘失败（不影响指标）：" + e.getMessage());
        }

        EvalReport recall3 = reports.get(1);
        EvalReport recall5 = reports.get(2);
        // 下限取实测值下方留余量，目的只是拦住「把知识库/切分/RRF 改坏」的回归
        assertThat(recall3.recallAtK()).as("Recall@3").isGreaterThanOrEqualTo(0.85D);
        assertThat(recall5.recallAtK()).as("Recall@5").isGreaterThanOrEqualTo(0.95D);
        assertThat(recall3.hitRate()).as("Top3 命中率").isGreaterThanOrEqualTo(0.95D);
        assertThat(recall3.mrr()).as("MRR").isGreaterThanOrEqualTo(0.80D);
    }

    private String renderMarkdown(List<EvalReport> reports, int chunkCount) {
        StringBuilder sb = new StringBuilder();
        sb.append("## RAG 离线基线（本地哈希 embedding）\n\n");
        sb.append("- 知识库片段数：").append(chunkCount).append('\n');
        sb.append("- 评测题数：").append(reports.get(0).totalQuestions()).append('\n');
        sb.append("- 数据集：`src/main/resources/eval/rag-qa.jsonl`\n\n");
        sb.append("| 指标 | k=1 | k=3 | k=5 |\n");
        sb.append("|---|---|---|---|\n");
        sb.append(formatRow("Recall@k", reports, EvalReport::recallAtK));
        sb.append(formatRow("MRR", reports, EvalReport::mrr));
        sb.append(formatRow("HitRate@k", reports, EvalReport::hitRate));
        for (EvalReport report : reports) {
            if (report.failures().isEmpty()) {
                continue;
            }
            sb.append("\n### k=").append(report.k()).append(" 未完全召回的题目（").
                    append(report.failures().size()).append(" 题）\n\n");
            for (EvalReport.CaseFailure failure : report.failures()) {
                sb.append("- ").append(failure.question()).
                        append("  期望=").append(failure.expectedKeywords()).
                        append("  召回=").append(failure.retrieved()).append('\n');
            }
        }
        return sb.toString();
    }

    private String formatRow(String label, List<EvalReport> reports,
                             java.util.function.ToDoubleFunction<EvalReport> getter) {
        StringBuilder row = new StringBuilder("| ").append(label).append(" |");
        for (EvalReport report : reports) {
            row.append(String.format(Locale.ROOT, " %.4f |", getter.applyAsDouble(report)));
        }
        return row.append('\n').toString();
    }

    /** 结果 JSON 直接序列化报告对象（字段名与 docs/ai-eval.md 引用一致），手拼字符串容易漏引号/逗号 */
    private String renderJson(List<EvalReport> reports, int chunkCount) {
        List<MetricJson> metrics = reports.stream().
                map(report -> new MetricJson(report.k(), report.topK(), report.recallAtK(), report.mrr(),
                        report.hitRate(), report.failures().size(), report.failures().stream().
                        map(failure -> new FailureJson(failure.question(), failure.expectedKeywords(),
                                failure.sourceHint(), failure.retrieved())).toList())).
                toList();
        return OBJECT_MAPPER.writerWithDefaultPrettyPrinter().
                writeValueAsString(new BaselineJson("RagBaselineEvalTest", "src/main/resources/eval/rag-qa.jsonl",
                        "local-hash", chunkCount, reports.get(0).totalQuestions(), metrics));
    }

    private record BaselineJson(String generatedBy, String dataset, String embedding, int chunkCount,
                                int totalQuestions, List<MetricJson> metrics) {
    }

    private record MetricJson(int k, int topK, double recallAtK, double mrr, double hitRate, int failureCount,
                              List<FailureJson> failures) {
    }

    private record FailureJson(String question, List<String> expectedKeywords, String sourceHint,
                               List<String> retrieved) {
    }
}
