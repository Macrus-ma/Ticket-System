package com.ticket.agent.application.eval;

import java.util.List;

/**
 * RAG 离线评测报告。
 * <p>
 * 三个指标对应三件不同的事：
 * <ul>
 *     <li>{@code recallAtK}：top-k 片段覆盖了多少人工标注的证据项（关键词 + 来源），衡量召回是否全；</li>
 *     <li>{@code mrr}：第一条证据出现的平均位置，衡量正确片段排得够不够靠前；</li>
 *     <li>{@code hitRate}：有多少题在 top-k 里至少命中一个证据项，衡量“完全检索不到”的比例。</li>
 * </ul>
 * {@code failures} 记录 recallAtK &lt; 1 的题目明细，直接用于定位“知识没被召回”还是“排序被挤下去”。
 * </p>
 */
public record EvalReport(
        String resource,
        int totalQuestions,
        int k,
        int topK,
        double recallAtK,
        double mrr,
        double hitRate,
        List<CaseFailure> failures
) {

    public EvalReport {
        failures = failures == null ? List.of() : List.copyOf(failures);
    }

    /**
     * 失败题目明细。
     *
     * @param keywordRanks 每个期望关键词的首次命中名次（0 表示未命中）
     * @param sourceRank   来源文件的首次命中名次（0 表示未命中）
     * @param retrieved    top-k 实际召回结果，格式「标题（来源）」
     */
    public record CaseFailure(
            String question,
            List<String> expectedKeywords,
            String sourceHint,
            int sourceRank,
            List<Integer> keywordRanks,
            List<String> retrieved
    ) {

        public CaseFailure {
            expectedKeywords = expectedKeywords == null ? List.of() : List.copyOf(expectedKeywords);
            keywordRanks = keywordRanks == null ? List.of() : List.copyOf(keywordRanks);
            retrieved = retrieved == null ? List.of() : List.copyOf(retrieved);
        }
    }
}
