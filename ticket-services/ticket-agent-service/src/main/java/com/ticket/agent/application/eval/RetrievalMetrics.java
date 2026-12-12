package com.ticket.agent.application.eval;

import java.util.Collection;
import java.util.List;

/**
 * 检索指标纯函数。
 * <p>
 * 为什么单独抽成纯类：Recall@k / MRR 的边界（空列表、k 超过结果条数、同一条期望项被多个片段重复命中）
 * 最容易写出 off-by-one，只有脱离 Spring 与检索实现才能把这些边界穷举成单测。
 * </p>
 * <p>
 * 约定：每个「期望项」在本次检索结果里的<b>首次命中名次</b>用正整数表示（1 起），未命中用 0 或负数表示。
 * 评测层负责把关键词/来源映射成名次，本类只负责数学，不依赖知识点。
 * </p>
 */
public final class RetrievalMetrics {

    private RetrievalMetrics() {
    }

    /**
     * Recall@k：期望项中在前 k 条结果内命中的比例。
     *
     * @param matchedRanks 每个期望项的首次命中名次（1 起；0/负数代表未命中）
     * @param k            截断名次，小于 1 时返回 0
     */
    public static double recallAtK(List<Integer> matchedRanks, int k) {
        if (matchedRanks == null || matchedRanks.isEmpty() || k < 1) {
            return 0D;
        }
        long hits = matchedRanks.stream()
                .filter(rank -> rank != null && rank > 0 && rank <= k)
                .count();
        return (double) hits / matchedRanks.size();
    }

    /**
     * MRR 的单题贡献：第一条命中名次的倒数；没有命中记 0。
     * 同一期望项即使被多个片段命中，也只取最小名次（名次越小越靠前）。
     */
    public static double reciprocalRank(List<Integer> matchedRanks) {
        int first = firstHitRank(matchedRanks);
        return first > 0 ? 1D / first : 0D;
    }

    /**
     * 命中率：前 k 条结果里至少命中一个期望项。
     */
    public static boolean hitAtK(List<Integer> matchedRanks, int k) {
        int first = firstHitRank(matchedRanks);
        return first > 0 && first <= k;
    }

    /**
     * 最小命中名次；全部未命中返回 -1（而不是 0，避免和名次 1 混淆）。
     */
    public static int firstHitRank(List<Integer> matchedRanks) {
        if (matchedRanks == null || matchedRanks.isEmpty()) {
            return -1;
        }
        return matchedRanks.stream()
                .filter(rank -> rank != null && rank > 0)
                .mapToInt(Integer::intValue)
                .min()
                .orElse(-1);
    }

    /**
     * 汇总平均值。评测报告需要对多道题求平均，空集合按 0 处理，避免除零。
     */
    public static double mean(Collection<Double> values) {
        if (values == null || values.isEmpty()) {
            return 0D;
        }
        double sum = 0D;
        for (Double value : values) {
            sum += value == null ? 0D : value;
        }
        return sum / values.size();
    }
}
