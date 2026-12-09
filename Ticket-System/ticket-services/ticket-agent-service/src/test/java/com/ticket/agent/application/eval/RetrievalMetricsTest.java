package com.ticket.agent.application.eval;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 检索指标边界单测：全中、全不中、部分命中、重复命中、k 超长、空输入。
 * 这些边界决定了评测报告是否可信，所以不依赖任何检索实现，直接喂名次。
 */
class RetrievalMetricsTest {

    @Test
    @DisplayName("全中：每个期望项都在 top-k 内命中，Recall=1、MRR=第一条名次的倒数")
    void shouldComputeFullHit() {
        List<Integer> ranks = List.of(1, 2, 3);

        assertThat(RetrievalMetrics.recallAtK(ranks, 3)).isEqualTo(1D);
        assertThat(RetrievalMetrics.reciprocalRank(ranks)).isEqualTo(1D);
        assertThat(RetrievalMetrics.hitAtK(ranks, 3)).isTrue();
        assertThat(RetrievalMetrics.firstHitRank(ranks)).isEqualTo(1);
    }

    @Test
    @DisplayName("全不中：Recall=0、MRR=0、命中率 false、firstHitRank 为 -1")
    void shouldComputeFullMiss() {
        List<Integer> ranks = List.of(0, -1, 0);

        assertThat(RetrievalMetrics.recallAtK(ranks, 3)).isZero();
        assertThat(RetrievalMetrics.reciprocalRank(ranks)).isZero();
        assertThat(RetrievalMetrics.hitAtK(ranks, 3)).isFalse();
        assertThat(RetrievalMetrics.firstHitRank(ranks)).isEqualTo(-1);
    }

    @Test
    @DisplayName("部分命中：按 k 截断，超出 k 的命中不计入 Recall，但 MRR 仍按真实名次")
    void shouldComputePartialHit() {
        List<Integer> ranks = List.of(1, 3, 0);

        assertThat(RetrievalMetrics.recallAtK(ranks, 1)).isEqualTo(1D / 3D);
        assertThat(RetrievalMetrics.recallAtK(ranks, 2)).isEqualTo(1D / 3D);
        assertThat(RetrievalMetrics.recallAtK(ranks, 3)).isEqualTo(2D / 3D);
        assertThat(RetrievalMetrics.reciprocalRank(ranks)).isEqualTo(1D);
        assertThat(RetrievalMetrics.hitAtK(ranks, 1)).isTrue();
    }

    @Test
    @DisplayName("部分命中且第一条在 k 之外：hitAtK 为 false，但 MRR 仍反映名次")
    void shouldNotCountHitOutsideK() {
        List<Integer> ranks = List.of(5);

        assertThat(RetrievalMetrics.recallAtK(ranks, 3)).isZero();
        assertThat(RetrievalMetrics.hitAtK(ranks, 3)).isFalse();
        assertThat(RetrievalMetrics.reciprocalRank(ranks)).isEqualTo(1D / 5D);
    }

    @Test
    @DisplayName("重复命中：同一条证据被多个片段命中只算一次（名次相同不重复计数）")
    void shouldDeduplicateRepeatedHits() {
        List<Integer> ranks = List.of(1, 1, 1);

        assertThat(RetrievalMetrics.recallAtK(ranks, 3)).isEqualTo(1D);
        assertThat(RetrievalMetrics.reciprocalRank(ranks)).isEqualTo(1D);
        assertThat(RetrievalMetrics.firstHitRank(ranks)).isEqualTo(1);
    }

    @Test
    @DisplayName("k 超长：大于结果条数时按全部结果计算，不应放大或缩小 Recall")
    void shouldHandleKLongerThanResults() {
        List<Integer> ranks = List.of(2, 4);

        assertThat(RetrievalMetrics.recallAtK(ranks, 100)).isEqualTo(1D);
        assertThat(RetrievalMetrics.recallAtK(ranks, 2)).isEqualTo(0.5D);
        assertThat(RetrievalMetrics.hitAtK(ranks, 100)).isTrue();
    }

    @Test
    @DisplayName("空输入与非法 k：返回 0 / false / -1，不抛异常")
    void shouldHandleEmptyAndInvalidK() {
        assertThat(RetrievalMetrics.recallAtK(List.of(), 3)).isZero();
        assertThat(RetrievalMetrics.recallAtK(null, 3)).isZero();
        assertThat(RetrievalMetrics.recallAtK(List.of(1), 0)).isZero();
        assertThat(RetrievalMetrics.recallAtK(List.of(1), -1)).isZero();
        assertThat(RetrievalMetrics.reciprocalRank(null)).isZero();
        assertThat(RetrievalMetrics.hitAtK(List.of(), 3)).isFalse();
        assertThat(RetrievalMetrics.firstHitRank(List.of())).isEqualTo(-1);
    }

    @Test
    @DisplayName("名次列表含 null 时按未命中处理")
    void shouldTreatNullRankAsMiss() {
        List<Integer> ranks = Arrays.asList(null, 2);

        assertThat(RetrievalMetrics.recallAtK(ranks, 2)).isEqualTo(0.5D);
        assertThat(RetrievalMetrics.firstHitRank(ranks)).isEqualTo(2);
    }

    @Test
    @DisplayName("mean：空集合为 0，空元素按 0 处理")
    void shouldComputeMeanSafely() {
        assertThat(RetrievalMetrics.mean(List.of())).isZero();
        assertThat(RetrievalMetrics.mean(Arrays.asList(null, 1D))).isEqualTo(0.5D);
        assertThat(RetrievalMetrics.mean(List.of(0.5D, 1D))).isEqualTo(0.75D);
    }
}
