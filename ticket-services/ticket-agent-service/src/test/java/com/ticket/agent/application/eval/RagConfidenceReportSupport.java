package com.ticket.agent.application.eval;

import com.ticket.agent.infrastructure.rag.HybridRetriever;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 检索评测的逐题指标与 95% 置信区间汇总，供多套留出集/对照组复用，避免每个评测测试重复实现。
 */
final class RagConfidenceReportSupport {

    static final int K = 3;
    static final int TOP_K = 3;

    private RagConfidenceReportSupport() {
    }

    static ConfidentReport evaluate(RagEvalDataset dataset, HybridRetriever retriever) {
        RagEvaluator evaluator = new RagEvaluator(dataset, retriever);
        EvalReport report = evaluator.evaluate(K, TOP_K);
        List<RagEvaluator.CaseScore> scores = evaluator.scoreCases(K, TOP_K);
        List<Double> recalls = scores.stream().map(RagEvaluator.CaseScore::recallAtK).toList();
        List<Double> mrrs = scores.stream().map(RagEvaluator.CaseScore::reciprocalRank).toList();
        int hits = (int) scores.stream().filter(RagEvaluator.CaseScore::hitAtK).count();
        int fullRecalls = (int) scores.stream().filter(score -> score.recallAtK() >= 1D).count();
        RetrievalConfidence.Interval recallInterval = RetrievalConfidence.bootstrapMean(recalls);
        RetrievalConfidence.Interval mrrInterval = RetrievalConfidence.bootstrapMean(mrrs);
        RetrievalConfidence.Interval hitInterval = RetrievalConfidence.wilson(hits, scores.size());
        RetrievalConfidence.Interval fullInterval = RetrievalConfidence.wilson(fullRecalls, scores.size());
        return new ConfidentReport(dataset.resourcePath(), scores.size(), report.recallAtK(), recallInterval,
                report.mrr(), mrrInterval, report.hitRate(), hitInterval,
                (double) fullRecalls / Math.max(1, scores.size()), fullInterval,
                report.failures().size(), scores.stream()
                .filter(score -> score.recallAtK() < 1D)
                .map(score -> score.evalCase().question()).toList());
    }

    static void assertWellFormed(ConfidentReport report, int minimumQuestions) {
        assertThat(report.totalQuestions())
                .as("留出集题量应达到 %d", minimumQuestions).isGreaterThanOrEqualTo(minimumQuestions);
        assertThat(report.recallAtK())
                .isBetween(report.recallInterval().lower(), report.recallInterval().upper());
        assertThat(report.hitRateAtK())
                .isBetween(report.hitInterval().lower(), report.hitInterval().upper());
        assertThat(report.recallInterval().lower()).isLessThanOrEqualTo(report.recallInterval().upper());
    }

    static Map<String, Object> reportMap(ConfidentReport report) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("dataset", report.dataset());
        map.put("totalQuestions", report.totalQuestions());
        map.put("recallAtK", report.recallAtK());
        map.put("recallAtK95CI", intervalMap(report.recallInterval()));
        map.put("mrr", report.mrr());
        map.put("mrr95CI", intervalMap(report.mrrInterval()));
        map.put("hitRateAtK", report.hitRateAtK());
        map.put("hitRateAtK95CI", intervalMap(report.hitInterval()));
        map.put("fullRecallRateAtK", report.fullRecallRateAtK());
        map.put("fullRecallRateAtK95CI", intervalMap(report.fullInterval()));
        map.put("missCount", report.missCount());
        map.put("missQuestions", report.missQuestions());
        return map;
    }

    static Map<String, Object> confidenceMethod() {
        Map<String, Object> confidence = new LinkedHashMap<>();
        confidence.put("binaryMetric", "Wilson score interval, 95%");
        confidence.put("meanMetric", "bootstrap percentile interval, 95%, 10000 resamples, fixed seed 20261220");
        return confidence;
    }

    private static Map<String, Object> intervalMap(RetrievalConfidence.Interval interval) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("lower", interval.lower());
        map.put("upper", interval.upper());
        return map;
    }

    record ConfidentReport(
            String dataset,
            int totalQuestions,
            double recallAtK,
            RetrievalConfidence.Interval recallInterval,
            double mrr,
            RetrievalConfidence.Interval mrrInterval,
            double hitRateAtK,
            RetrievalConfidence.Interval hitInterval,
            double fullRecallRateAtK,
            RetrievalConfidence.Interval fullInterval,
            int missCount,
            List<String> missQuestions
    ) {
    }
}
