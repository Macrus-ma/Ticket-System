package com.ticket.common.sharding.algorithm;

import org.apache.shardingsphere.sharding.api.sharding.complex.ComplexKeysShardingAlgorithm;
import org.apache.shardingsphere.sharding.api.sharding.complex.ComplexKeysShardingValue;

import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Properties;
import java.util.Set;

/**
 * 复合取模分片算法（CLASS_BASED / COMPLEX）。
 * <p>
 * 只做一件事：把「分片基因」映射成 {@code 库序号, 表序号}。同一个算法实例既可用于库策略也可用于表策略，
 * 通过 {@code target=database|table} 区分。
 * </p>
 *
 * <p>分片基因的取法对三类列都成立：</p>
 * <ul>
 *     <li>{@code user_id}：直接取末 4 位（user_id % 10000，10000 同时被 2/4/8 整除，不影响取模结果）；</li>
 *     <li>{@code order_number}：订单号末 4 位就是 user_id % 10000（由雪花 ID 生成器拼接）；</li>
 *     <li>{@code out_order_no}：支付单号 = "P" + 订单号，末 4 位同样带基因，前缀字符自动忽略。</li>
 * </ul>
 *
 * <p>因此「按订单号点查」和「按用户查列表」路由到同一个分片，父子表（订单明细、购票人快照）只要带上
 * order_number 就与主表同分片，不需要跨库 JOIN。</p>
 *
 * <p>不带任何分片列时返回全部物理表（广播），保证无分片键的统计类 SQL 仍然可用。</p>
 */
public final class CompositeModShardingAlgorithm implements ComplexKeysShardingAlgorithm<Comparable<?>> {

    private static final String PROP_TARGET = "target";
    private static final String PROP_DATABASE_COUNT = "database-count";
    private static final String PROP_TABLE_COUNT = "table-count";
    private static final String PROP_DATABASE_PREFIX = "database-prefix";
    private static final String PROP_TABLE_PREFIX = "table-prefix";
    private static final String PROP_PARTITION_COLUMNS = "partition-columns";
    private static final String PROP_SUFFIX_LENGTH = "suffix-length";
    private static final String TARGET_DATABASE = "database";

    private String target = "table";

    private int databaseCount = 2;

    private int tableCount = 4;

    private String databasePrefix = "ds_";

    private String tablePrefix = "";

    private int suffixLength = 4;

    private List<String> partitionColumns = List.of("user_id", "order_number", "out_order_no");

    @Override
    public void init(Properties props) {
        if (props == null || props.isEmpty()) {
            return;
        }
        target = props.getProperty(PROP_TARGET, target);
        databaseCount = intProp(props, PROP_DATABASE_COUNT, databaseCount);
        tableCount = intProp(props, PROP_TABLE_COUNT, tableCount);
        databasePrefix = props.getProperty(PROP_DATABASE_PREFIX, databasePrefix);
        tablePrefix = props.getProperty(PROP_TABLE_PREFIX, tablePrefix);
        suffixLength = intProp(props, PROP_SUFFIX_LENGTH, suffixLength);
        String columns = props.getProperty(PROP_PARTITION_COLUMNS);
        if (columns != null && !columns.isBlank()) {
            partitionColumns = List.of(columns.split(","));
        }
    }

    @Override
    public String getType() {
        return "COMPOSITE_MOD";
    }

    @Override
    public Collection<String> doSharding(Collection<String> availableTargetNames,
                                         ComplexKeysShardingValue<Comparable<?>> shardingValue) {
        Set<Long> genes = resolveGenes(shardingValue);
        if (genes.isEmpty()) {
            // 没有分片键：广播到全部物理表，由 ShardingSphere 归并结果
            return availableTargetNames;
        }
        boolean forDatabase = TARGET_DATABASE.equalsIgnoreCase(target);
        String prefix = forDatabase ? databasePrefix : tablePrefix;
        Set<String> routes = new LinkedHashSet<>();
        for (long gene : genes) {
            long index = forDatabase ? (gene / tableCount) % databaseCount : gene % tableCount;
            String route = prefix + index;
            if (!availableTargetNames.contains(route)) {
                return availableTargetNames;
            }
            routes.add(route);
        }
        return routes;
    }

    /** 同时处理等值和 IN 条件，确保批量点查覆盖每个值对应的分片。 */
    private Set<Long> resolveGenes(ComplexKeysShardingValue<Comparable<?>> shardingValue) {
        if (shardingValue == null) {
            return Set.of();
        }
        for (String column : partitionColumns) {
            Collection<Comparable<?>> values = shardingValue.getColumnNameAndShardingValuesMap().get(column);
            if (values == null || values.isEmpty()) {
                continue;
            }
            Set<Long> genes = new LinkedHashSet<>();
            for (Comparable<?> value : values) {
                Optional<Long> gene = parseGene(value);
                if (gene.isEmpty()) {
                    return Set.of();
                }
                genes.add(gene.get());
            }
            return genes;
        }
        return Set.of();
    }

    /**
     * 解析末位基因：订单号/支付单号末尾固定是 user_id % 10000 的数字，前缀字符（如支付单号的 P/R）会被忽略。
     * 无法解析时返回空，由调用方退化为广播。
     */
    private Optional<Long> parseGene(Object raw) {
        if (raw == null) {
            return Optional.empty();
        }
        String text = String.valueOf(raw).trim();
        if (text.isEmpty()) {
            return Optional.empty();
        }
        int end = text.length();
        int start = Math.max(0, end - Math.max(1, suffixLength));
        String suffix = text.substring(start, end);
        if (!isDigits(suffix)) {
            return Optional.empty();
        }
        try {
            return Optional.of(Long.parseLong(suffix));
        } catch (NumberFormatException e) {
            return Optional.empty();
        }
    }

    private static boolean isDigits(String text) {
        for (int i = 0; i < text.length(); i++) {
            if (!Character.isDigit(text.charAt(i))) {
                return false;
            }
        }
        return true;
    }

    private static int intProp(Properties props, String key, int defaultValue) {
        String value = props.getProperty(key);
        if (value == null || value.isBlank()) {
            return defaultValue;
        }
        try {
            return Integer.parseInt(value.trim());
        } catch (NumberFormatException e) {
            return defaultValue;
        }
    }
}
