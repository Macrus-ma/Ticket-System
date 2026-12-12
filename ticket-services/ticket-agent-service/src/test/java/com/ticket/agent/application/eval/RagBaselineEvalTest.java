package com.ticket.agent.application.eval;

import com.ticket.agent.infrastructure.config.AgentAiProperties;
import com.ticket.agent.infrastructure.rag.HybridRetriever;
import com.ticket.agent.infrastructure.rag.KnowledgeBase;
import com.ticket.agent.infrastructure.rag.KnowledgeVectorIndex;
import com.ticket.agent.infrastructure.rag.embedding.LocalHashEmbeddingModel;
import org.junit.jupiter.api.Test;
import org.springframework.ai.vectorstore.SimpleVectorStore;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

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

    @Test
    void baselineMetricsAreStable() throws IOException {
        AgentAiProperties properties = new AgentAiProperties();
        KnowledgeBase knowledgeBase = new KnowledgeBase();
        knowledgeBase.load();

        LocalHashEmbeddingModel embeddingModel =
                new LocalHashEmbeddingModel(properties.getEmbedding().getDimensions());
        SimpleVectorStore vectorStore = SimpleVectorStore.builder(embeddingModel).build();
        KnowledgeVectorIndex vectorIndex = new KnowledgeVectorIndex(knowledgeBase, vectorStore, properties);
        vectorIndex.buildIndex();

        HybridRetriever retriever = new HybridRetriever(knowledgeBase, vectorIndex, properties);
        RagEvaluator evaluator = new RagEvaluator(new RagEvalDataset(), retriever);

        List<EvalReport> reports = new ArrayList<>();
        reports.add(evaluator.evaluate(1, 3));
        reports.add(evaluator.evaluate(3, 3));
        reports.add(evaluator.evaluate(5, 5));

        int totalQuestions = reports.get(0).totalQuestions();
        assertEquals(35, totalQuestions, "评测集题数与 docs/ai-eval.md 记录的 35 题不一致，请同步更新文档");
        assertEquals(knowledgeBase.allChunks().size() > 0, true, "规则知识库为空，检索无从谈起");

        String markdown = renderMarkdown(reports, knowledgeBase.allChunks().size());
        System.out.println(markdown);
        // best-effort 落盘：CI 里 target 目录可写时产出机器可读结果，只读环境下不影响测试结论
        try {
            Path output = Path.of("target", "rag-eval-baseline.json");
            Files.createDirectories(output.getParent());
            Files.writeString(output, renderJson(reports, knowledgeBase.allChunks().size()), StandardCharsets.UTF_8);
            System.out.println("[RAG-EVAL] 结果已写入 " + output.toAbsolutePath());
        } catch (IOException | RuntimeException e) {
            System.out.println("[RAG-EVAL] 结果落盘失败（不影响指标）：" + e.getMessage());
        }

        EvalReport recall3 = reports.get(1);
        EvalReport recall5 = reports.get(2);
        // 下限取实测值下方留余量，目的只是拦住「把知识库/切分/RRF 改坏」的回归
        assertTrue(recall3.recallAtK() >= 0.85D,
                "Recall@3 退化：" + recall3.recallAtK() + "，查看失败明细后决定是修检索还是修评测集");
        assertTrue(recall5.recallAtK() >= 0.95D, "Recall@5 退化：" + recall5.recallAtK());
        assertTrue(recall3.hitRate() >= 0.95D, "Top3 命中率退化：" + recall3.hitRate());
        assertTrue(recall3.mrr() >= 0.80D, "MRR 退化：" + recall3.mrr());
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
            sb.append("\n### k=").append(report.k()).append(" 未完全召回的题目（")
                    .append(report.failures().size()).append(" 题）\n\n");
            for (EvalReport.CaseFailure failure : report.failures()) {
                sb.append("- ").append(failure.question())
                        .append("  期望=").append(failure.expectedKeywords())
                        .append("  召回=").append(failure.retrieved()).append('\n');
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

    private String renderJson(List<EvalReport> reports, int chunkCount) {
        StringBuilder sb = new StringBuilder();
        sb.append("{\n");
        sb.append("  \"generatedBy\": \"RagBaselineEvalTest\",\n");
        sb.append("  \"dataset\": \"src/main/resources/eval/rag-qa.jsonl\",\n");
        sb.append("  \"embedding\": \"local-hash\",\n");
        sb.append("  \"chunkCount\": ").append(chunkCount).append(",\n");
        sb.append("  \"totalQuestions\": ").append(reports.get(0).totalQuestions()).append(",\n");
        sb.append("  \"metrics\": [\n");
        for (int i = 0; i < reports.size(); i++) {
            EvalReport r = reports.get(i);
            sb.append("    {");
            sb.append("\"k\": ").append(r.k()).append(", ");
            sb.append("\"topK\": ").append(r.topK()).append(", ");
            sb.append("\"recallAtK\": ").append(r.recallAtK()).append(", ");
            sb.append("\"mrr\": ").append(r.mrr()).append(", ");
            sb.append("\"hitRate\": ").append(r.hitRate()).append(", ");
            sb.append("\"failureCount\": ").append(r.failures().size());
            sb.append("}");
            sb.append(i == reports.size() - 1 ? "\n" : ",\n");
        }
        sb.append("  ]\n");
        sb.append("}\n");
        return sb.toString();
    }
}
