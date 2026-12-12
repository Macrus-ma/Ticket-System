package com.ticket.program.infrastructure.cache;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Arrays;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 布隆过滤器哈希计算单测：位数组大小/哈希个数推导、下标范围、确定性与分散性。
 */
class BloomFilterHasherTest {

    @Test
    @DisplayName("按 10 万元素 1% 误判率推导：位数组约 95 万位、哈希约 7 个")
    void shouldDeriveReasonableParameters() {
        long bits = BloomFilterHasher.optimalBits(100_000L, 0.01d);
        int hashes = BloomFilterHasher.optimalHashCount(bits, 100_000L);

        assertThat(bits).isBetween(900_000L, 1_000_000L);
        assertThat(hashes).isBetween(6, 8);
    }

    @Test
    @DisplayName("位数组大小与哈希个数有上下限，异常配置也能收敛")
    void shouldClampParameters() {
        assertThat(BloomFilterHasher.optimalBits(0L, 0.5d)).isGreaterThanOrEqualTo(64L);
        assertThat(BloomFilterHasher.optimalBits(10_000_000L, 1e-9d)).isLessThanOrEqualTo(1L << 27);
        assertThat(BloomFilterHasher.optimalHashCount(64L, 100_000L)).isEqualTo(1);
        assertThat(BloomFilterHasher.optimalHashCount(1L << 30, 1L)).isLessThanOrEqualTo(16);
    }

    @Test
    @DisplayName("同一个元素每次得到相同的 k 个下标，且下标都在位数组范围内")
    void shouldBeDeterministicAndInRange() {
        long bits = BloomFilterHasher.optimalBits(10_000L, 0.01d);
        int hashes = BloomFilterHasher.optimalHashCount(bits, 10_000L);

        int[] first = BloomFilterHasher.bitIndexes(123456789L, bits, hashes);
        int[] second = BloomFilterHasher.bitIndexes(123456789L, bits, hashes);

        assertThat(first).isEqualTo(second);
        assertThat(first).hasSize(hashes);
        assertThat(Arrays.stream(first).allMatch(index -> index >= 0 && index < (int) bits)).isTrue();
    }

    @Test
    @DisplayName("不同元素的下标集合应明显不同（分布不退化）")
    void shouldDifferForDifferentValues() {
        long bits = BloomFilterHasher.optimalBits(10_000L, 0.01d);
        int hashes = BloomFilterHasher.optimalHashCount(bits, 10_000L);

        int[] first = BloomFilterHasher.bitIndexes(1L, bits, hashes);
        int[] second = BloomFilterHasher.bitIndexes(2L, bits, hashes);

        assertThat(Arrays.equals(first, second)).isFalse();
    }

    @Test
    @DisplayName("offsets 去重后仍可用作 Redis SETBIT 参数")
    void shouldProduceDistinctOffsets() {
        long bits = BloomFilterHasher.optimalBits(100_000L, 0.01d);
        int hashes = BloomFilterHasher.optimalHashCount(bits, 100_000L);

        long[] offsets = BloomFilterHasher.offsets(42L, bits, hashes);

        assertThat(offsets).isNotEmpty();
        assertThat(Arrays.stream(offsets).distinct().count()).isEqualTo(offsets.length);
        assertThat(offsets).isSorted();
    }
}
