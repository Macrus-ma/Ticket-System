package com.ticket.agent.application.eval;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class RetrievalConfidenceTest {

    @Test
    @DisplayName("Wilson 区间覆盖 0/5、5/5 的边界并随样本量增大而收窄")
    void wilsonIntervalsAreSane() {
        var zero = RetrievalConfidence.wilson(0, 5);
        var all = RetrievalConfidence.wilson(5, 5);
        var small = RetrievalConfidence.wilson(3, 5);
        var large = RetrievalConfidence.wilson(60, 100);

        assertThat(zero.lower()).isZero();
        assertThat(zero.upper()).isBetween(0.4, 0.6);
        assertThat(all.upper()).isEqualTo(1D);
        assertThat(all.lower()).isBetween(0.4, 0.6);
        assertThat(small.lower()).isLessThan(0.6);
        assertThat(small.upper()).isGreaterThan(0.6);
        assertThat(large.upper() - large.lower()).isLessThan(0.25);
    }

    @Test
    @DisplayName("bootstrap 均值区间固定种子可复现并包含样本均值")
    void bootstrapMeanIsReproducible() {
        List<Double> values = new ArrayList<>();
        for (int i = 0; i < 100; i++) {
            values.add(i % 4 == 0 ? 0D : 1D);
        }
        double mean = values.stream().mapToDouble(Double::doubleValue).average().orElse(0);

        var first = RetrievalConfidence.bootstrapMean(values);
        var second = RetrievalConfidence.bootstrapMean(values);

        assertThat(first).isEqualTo(second);
        assertThat(first.lower()).isLessThanOrEqualTo(mean);
        assertThat(first.upper()).isGreaterThanOrEqualTo(mean);
        assertThat(first.upper() - first.lower()).isLessThan(0.3);
    }
}
