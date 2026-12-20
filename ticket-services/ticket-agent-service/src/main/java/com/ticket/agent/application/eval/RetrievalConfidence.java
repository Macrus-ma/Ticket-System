package com.ticket.agent.application.eval;

import java.util.Arrays;
import java.util.List;
import java.util.Random;

/**
 * 小样本评测的置信区间：二值命中率用 Wilson 区间，均值类指标用固定种子的 bootstrap 百分位区间，
 * 避免只报一个点估计而看不出样本量带来的不确定性。
 */
public final class RetrievalConfidence {

    private static final double Z_95 = 1.959963984540054D;
    private static final int DEFAULT_RESAMPLES = 10_000;
    private static final long DEFAULT_SEED = 20261220L;

    private RetrievalConfidence() {
    }

    public static Interval wilson(int successes, int total) {
        if (total <= 0) {
            return new Interval(0D, 0D);
        }
        double p = Math.max(0D, Math.min(1D, successes / (double) total));
        double denominator = 1D + Z_95 * Z_95 / total;
        double center = (p + Z_95 * Z_95 / (2D * total)) / denominator;
        double half = Z_95 * Math.sqrt((p * (1D - p) + Z_95 * Z_95 / (4D * total)) / total) / denominator;
        return new Interval(clamp(center - half), clamp(center + half));
    }

    public static Interval bootstrapMean(List<Double> values) {
        return bootstrapMean(values, DEFAULT_RESAMPLES, DEFAULT_SEED);
    }

    public static Interval bootstrapMean(List<Double> values, int resamples, long seed) {
        if (values == null || values.isEmpty()) {
            return new Interval(0D, 0D);
        }
        Random random = new Random(seed);
        double[] means = new double[Math.max(1, resamples)];
        for (int i = 0; i < means.length; i++) {
            double sum = 0D;
            for (int j = 0; j < values.size(); j++) {
                sum += values.get(random.nextInt(values.size()));
            }
            means[i] = sum / values.size();
        }
        Arrays.sort(means);
        return new Interval(percentile(means, 0.025D), percentile(means, 0.975D));
    }

    private static double percentile(double[] sorted, double quantile) {
        if (sorted.length == 0) {
            return 0D;
        }
        int index = (int) Math.floor(quantile * (sorted.length - 1));
        return sorted[Math.max(0, Math.min(sorted.length - 1, index))];
    }

    private static double clamp(double value) {
        return Math.max(0D, Math.min(1D, value));
    }

    public record Interval(double lower, double upper) {
    }
}
