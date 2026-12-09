package com.ticket.agent.application.eval;

import com.ticket.agent.domain.model.KnowledgeChunk;
import com.ticket.agent.infrastructure.rag.HybridRetriever;
import com.ticket.agent.infrastructure.rag.RagResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * RAG 离线评测器：跑真实混合检索，用人工标注的关键词/来源算 Recall@k、MRR 与命中率。
 * <p>
 * <b>当前 embedding 是本地哈希向量（{@code LocalHashEmbeddingModel}），只把「用词重合」变成余弦相似度，
 * 没有语义泛化能力</b>（同义改写、跨领域近义表达都召不回）。所以这份报告的意义不是“RAG 效果好不好”，
 * 而是<b>替换成真实 embedding 之前的基线</b>：改动知识库、切分策略、RRF 参数或 embedding 之后重跑同一套题，
 * 指标的变化才有可比性。等 {@code ticket.ai.embedding.provider=openai} 落地后，用同一命令对比即可判断收益。
 * </p>
 * <p>
 * 为什么放在 application 层：它不引入新的存储与协议，只是「读评测集 + 调检索 + 算指标」的用例编排，
 * 管理端接口与将来的定时回归都可以复用。
 * </p>
 */
@Service
public class RagEvaluator {

    private static final Logger log = LoggerFactory.getLogger(RagEvaluator.class);

    private static final String RESOURCE_PATH = "eval/rag-qa.jsonl";

    /** 名次超过这个值没有业务意义（知识库总共 11 个片段），同时防止有人传 k=100000 拖慢接口 */
    private static final int MAX_K = 20;

    private final RagEvalDataset dataset;

    private final HybridRetriever hybridRetriever;

    public RagEvaluator(RagEvalDataset dataset, HybridRetriever hybridRetriever) {
        this.dataset = dataset;
        this.hybridRetriever = hybridRetriever;
    }

    /**
     * 跑一遍全量评测。
     *
     * @param k    指标截断名次（Recall@k / 命中率），默认由接口给 3
     * @param topK 实际召回片段数；小于 k 时按 k 召回，否则会出现“k=5 但只有 3 条结果”的失真指标
     */
    public EvalReport evaluate(int k, int topK) {
        int safeK = clamp(k);
        int safeTopK = clamp(topK);
        int retrievalDepth = Math.max(safeK, safeTopK);
        List<RagEvalCase> cases = dataset.cases();
        if (cases.isEmpty()) {
            return new EvalReport(RESOURCE_PATH, 0, safeK, safeTopK, 0D, 0D, 0D, List.of());
        }
        List<Double> recalls = new ArrayList<>(cases.size());
        List<Double> reciprocalRanks = new ArrayList<>(cases.size());
        List<EvalReport.CaseFailure> failures = new ArrayList<>();
        int hitCount = 0;
        for (RagEvalCase evalCase : cases) {
            RagResult result = hybridRetriever.retrieve(evalCase.question(), retrievalDepth);
            List<KnowledgeChunk> chunks = result.knowledgeChunks();

            List<Integer> keywordRanks = new ArrayList<>(evalCase.expectedKeywords().size());
            List<Integer> ranks = new ArrayList<>(evalCase.expectedKeywords().size() + 1);
            for (String keyword : evalCase.expectedKeywords()) {
                int rank = firstKeywordRank(chunks, keyword);
                keywordRanks.add(rank);
                ranks.add(rank);
            }
            int sourceRank = evalCase.sourceHint().isBlank() ? -1 : firstSourceRank(chunks, evalCase.sourceHint());
            if (!evalCase.sourceHint().isBlank()) {
                // 来源也算一个期望项：只关键词命中但来源跑偏，同样说明检索质量有问题
                ranks.add(sourceRank);
            }

            double recall = RetrievalMetrics.recallAtK(ranks, safeK);
            recalls.add(recall);
            reciprocalRanks.add(RetrievalMetrics.reciprocalRank(ranks));
            if (RetrievalMetrics.hitAtK(ranks, safeK)) {
                hitCount++;
            }
            if (recall < 1D) {
                failures.add(new EvalReport.CaseFailure(evalCase.question(), evalCase.expectedKeywords(),
                        evalCase.sourceHint(), sourceRank, keywordRanks, formatRetrieved(chunks)));
            }
        }
        EvalReport report = new EvalReport(RESOURCE_PATH, cases.size(), safeK, safeTopK,
                round(RetrievalMetrics.mean(recalls)), round(RetrievalMetrics.mean(reciprocalRanks)),
                round((double) hitCount / cases.size()), failures);
        log.info("RAG 评测完成 questions={} k={} topK={} recall@k={} mrr={} hitRate={} failures={}",
                report.totalQuestions(), report.k(), report.topK(), report.recallAtK(), report.mrr(),
                report.hitRate(), report.failures().size());
        return report;
    }

    /**
     * 关键词匹配前先去掉所有空白并转小写：知识库是 Markdown，「48 小时」「1~3 个工作日」这类词
     * 中间的空格/换行会让直接 contains 漏判，而评测关心的只是“证据词在不在片段里”。
     */
    private int firstKeywordRank(List<KnowledgeChunk> chunks, String keyword) {
        String expected = normalize(keyword);
        if (expected.isEmpty()) {
            return -1;
        }
        for (int i = 0; i < chunks.size(); i++) {
            KnowledgeChunk chunk = chunks.get(i);
            if (normalize(chunk.title() + "\n" + chunk.content()).contains(expected)) {
                return i + 1;
            }
        }
        return -1;
    }

    private int firstSourceRank(List<KnowledgeChunk> chunks, String sourceHint) {
        String expected = normalize(sourceHint);
        for (int i = 0; i < chunks.size(); i++) {
            if (normalize(chunks.get(i).source()).equals(expected)) {
                return i + 1;
            }
        }
        return -1;
    }

    private List<String> formatRetrieved(List<KnowledgeChunk> chunks) {
        List<String> result = new ArrayList<>(chunks.size());
        for (KnowledgeChunk chunk : chunks) {
            result.add(chunk.title() + "（" + chunk.source() + "）");
        }
        return result;
    }

    private String normalize(String text) {
        return text == null ? "" : text.replaceAll("\\s+", "").toLowerCase(Locale.ROOT);
    }

    private int clamp(int value) {
        return Math.max(1, Math.min(value, MAX_K));
    }

    private double round(double value) {
        return Math.round(value * 10000D) / 10000D;
    }
}
