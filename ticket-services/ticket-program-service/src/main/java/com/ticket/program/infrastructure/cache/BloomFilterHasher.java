package com.ticket.program.infrastructure.cache;

import java.util.Arrays;

/**
 * 布隆过滤器哈希计算（纯函数，便于单测）。
 * <p>
 * 采用「双哈希 + 线性组合」生成 k 个位下标：{@code h_i = (h1 + i * h2) mod m}，
 * 只需一次 64 位混合就能模拟多个独立哈希，避免为每个位单独计算一次哈希。
 * 位数组大小与哈希个数按期望元素数和误判率推导，而不是拍脑袋写死。
 * </p>
 */
public final class BloomFilterHasher {

    private static final double LN2 = Math.log(2);

    /** 位数组上限：约 16MB，防止配置异常把 Redis bitmap 撑爆 */
    private static final long MAX_BITS = 1L << 27;

    private BloomFilterHasher() {
    }

    /** m = -n * ln(p) / (ln2)^2，向上取整并做上下限收敛 */
    public static long optimalBits(long expectedInsertions, double falsePositiveRate) {
        long expected = Math.max(1L, expectedInsertions);
        double rate = Math.min(Math.max(falsePositiveRate, 1e-6d), 0.5d);
        long bits = (long) Math.ceil(-expected * Math.log(rate) / (LN2 * LN2));
        return Math.min(Math.max(bits, 64L), MAX_BITS);
    }

    /** k = (m / n) * ln2，四舍五入并收敛到 [1, 16] */
    public static int optimalHashCount(long bitSize, long expectedInsertions) {
        long expected = Math.max(1L, expectedInsertions);
        int hashes = (int) Math.round((double) bitSize / expected * LN2);
        return Math.min(Math.max(hashes, 1), 16);
    }

    /** 计算一个元素命中的 k 个位下标 */
    public static int[] bitIndexes(long value, long bitSize, int hashCount) {
        if (bitSize <= 0) {
            throw new IllegalArgumentException("bitSize 必须大于 0");
        }
        int count = Math.max(1, hashCount);
        long h1 = mix64(value);
        // h2 必须为奇数，保证与任意 2 的幂长度的位数组互质，减少环路
        long h2 = mix64(value ^ 0x9E3779B97F4A7C15L) | 1L;
        int[] indexes = new int[count];
        for (int i = 0; i < count; i++) {
            indexes[i] = (int) Math.floorMod(h1 + (long) i * h2, bitSize);
        }
        return indexes;
    }

    /** 把 k 个下标展开成可以直接发给 Redis 的参数（去重后按升序，便于检查） */
    public static long[] offsets(long value, long bitSize, int hashCount) {
        int[] indexes = bitIndexes(value, bitSize, hashCount);
        return Arrays.stream(indexes).distinct().sorted().asLongStream().toArray();
    }

    /** MurmurHash3 的 64 位收尾混合，雪崩效果好且无状态 */
    static long mix64(long value) {
        long z = value;
        z = (z ^ (z >>> 33)) * 0xff51afd7ed558ccdL;
        z = (z ^ (z >>> 33)) * 0xc4ceb9fe1a85ec53L;
        return z ^ (z >>> 33);
    }
}
