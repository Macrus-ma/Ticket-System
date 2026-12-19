package com.ticket.common.sharding.yaml;

import com.ticket.common.sharding.config.ShardingProperties;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 把 {@link ShardingProperties} 翻译成 ShardingSphere-JDBC 的 YAML。
 * <p>
 * 用 YAML 而不是 Java API 构造规则，是因为 5.5.x 的 {@code DataSourceProvidedDatabaseConfiguration}
 * 需要从连接池里反解标准属性，而 YAML 声明的数据源由 ShardingSphere 自己创建连接池，属性一定完整；
 * 同时规则文本可以直接打日志排查，和官方文档一一对应。
 * </p>
 */
public final class ShardingYamlBuilder {

    private ShardingYamlBuilder() {
    }

    public static String build(ShardingProperties properties) {
        validate(properties);
        StringBuilder yaml = new StringBuilder(1024);
        yaml.append("databaseName: ").append(quote(properties.getDatabaseName())).append('\n');
        appendDataSources(yaml, properties);
        yaml.append("rules:\n");
        yaml.append("  - !SHARDING\n");
        appendTables(yaml, properties);
        appendBindingGroups(yaml, properties);
        appendAlgorithms(yaml, properties);
        appendSingleRule(yaml, properties);
        appendProps(yaml, properties);
        return yaml.toString();
    }

    /**
     * 追加单表规则：票务、限购等单表与订单分片表同库，保证交易核心的本地事务可以同时写两类表。
     * 必须放在 SHARDING 规则之后、根 props 之前，才能保持 rules 列表结构合法。
     */
    private static void appendSingleRule(StringBuilder yaml, ShardingProperties properties) {
        if (properties.getSingleTables().isEmpty()) {
            return;
        }
        yaml.append("  - !SINGLE\n");
        yaml.append("    tables:\n");
        for (String table : properties.getSingleTables()) {
            yaml.append("      - ").append(quote(table)).append('\n');
        }
        String defaultDataSource = properties.getSingleDefaultDataSource();
        if (defaultDataSource != null && !defaultDataSource.isBlank()) {
            yaml.append("    defaultDataSource: ").append(defaultDataSource).append('\n');
        }
    }

    private static void validate(ShardingProperties properties) {
        if (properties.getDataSources().isEmpty()) {
            throw new IllegalStateException("ticket.sharding.data-sources 不能为空：分库分表至少需要一个物理库");
        }
        if (properties.getTables().isEmpty()) {
            throw new IllegalStateException("ticket.sharding.tables 不能为空：没有分片表规则");
        }
        properties.getTables().forEach((logicalTable, spec) -> {
            if (spec.getShardingColumns().isEmpty()) {
                throw new IllegalStateException("逻辑表 " + logicalTable + " 未配置 sharding-columns");
            }
        });
    }

    private static void appendDataSources(StringBuilder yaml, ShardingProperties properties) {
        yaml.append("dataSources:\n");
        for (Map.Entry<String, ShardingProperties.DataSourceSpec> entry : properties.getDataSources().entrySet()) {
            ShardingProperties.DataSourceSpec spec = entry.getValue();
            yaml.append("  ").append(entry.getKey()).append(":\n");
            yaml.append("    dataSourceClassName: ").append(properties.getDataSourceClassName()).append('\n');
            yaml.append("    driverClassName: ").append(properties.getDriverClassName()).append('\n');
            yaml.append("    jdbcUrl: ").append(quote(spec.getUrl())).append('\n');
            yaml.append("    username: ").append(quote(nullToEmpty(spec.getUsername()))).append('\n');
            yaml.append("    password: ").append(quote(nullToEmpty(spec.getPassword()))).append('\n');
            int poolSize = spec.getMaximumPoolSize() == null ? properties.getMaximumPoolSize() : spec.getMaximumPoolSize();
            yaml.append("    maximumPoolSize: ").append(poolSize).append('\n');
        }
    }

    private static void appendTables(StringBuilder yaml, ShardingProperties properties) {
        yaml.append("    tables:\n");
        for (Map.Entry<String, ShardingProperties.TableSpec> entry : properties.getTables().entrySet()) {
            String logicalTable = entry.getKey();
            ShardingProperties.TableSpec spec = entry.getValue();
            int tableCount = properties.tableCountOf(spec);
            String tablePrefix = properties.tablePrefixOf(logicalTable, spec);
            String shardingColumns = String.join(",", spec.getShardingColumns());

            yaml.append("      ").append(logicalTable).append(":\n");
            yaml.append("        actualDataNodes: ").append(quote(properties.getDatabasePrefix() + "${0.."
                    + (properties.getDatabaseCount() - 1) + "}." + tablePrefix + "${0.." + (tableCount - 1) + "}")).
                    append('\n');
            appendStrategy(yaml, "databaseStrategy", logicalTable, shardingColumns, true);
            appendStrategy(yaml, "tableStrategy", logicalTable, shardingColumns, false);
        }
    }

    private static void appendStrategy(StringBuilder yaml, String strategyName, String logicalTable,
                                       String shardingColumns, boolean forDatabase) {
        yaml.append("        ").append(strategyName).append(":\n");
        yaml.append("          complex:\n");
        yaml.append("            shardingColumns: ").append(shardingColumns).append('\n');
        yaml.append("            shardingAlgorithmName: ").append(algorithmName(logicalTable, forDatabase)).append('\n');
    }

    private static void appendBindingGroups(StringBuilder yaml, ShardingProperties properties) {
        List<String> groups = properties.getBindingGroups();
        if (groups.isEmpty()) {
            return;
        }
        yaml.append("    bindingTables:\n");
        for (String group : groups) {
            yaml.append("      - ").append(quote(group)).append('\n');
        }
    }

    private static void appendAlgorithms(StringBuilder yaml, ShardingProperties properties) {
        yaml.append("    shardingAlgorithms:\n");
        for (Map.Entry<String, ShardingProperties.TableSpec> entry : properties.getTables().entrySet()) {
            String logicalTable = entry.getKey();
            ShardingProperties.TableSpec spec = entry.getValue();
            int tableCount = properties.tableCountOf(spec);
            String tablePrefix = properties.tablePrefixOf(logicalTable, spec);
            String partitionColumns = String.join(",", spec.getShardingColumns());
            for (boolean forDatabase : new boolean[]{true, false}) {
                yaml.append("      ").append(algorithmName(logicalTable, forDatabase)).append(":\n");
                yaml.append("        type: CLASS_BASED\n");
                yaml.append("        props:\n");
                yaml.append("          strategy: COMPLEX\n");
                yaml.append("          algorithmClassName: com.ticket.common.sharding.algorithm.CompositeModShardingAlgorithm\n");
                yaml.append("          target: ").append(forDatabase ? "database" : "table").append('\n');
                yaml.append("          database-count: ").append(properties.getDatabaseCount()).append('\n');
                yaml.append("          table-count: ").append(tableCount).append('\n');
                yaml.append("          database-prefix: ").append(properties.getDatabasePrefix()).append('\n');
                yaml.append("          table-prefix: ").append(tablePrefix).append('\n');
                yaml.append("          partition-columns: ").append(partitionColumns).append('\n');
                yaml.append("          suffix-length: ").append(properties.getOrderNumberSuffixLength()).append('\n');
            }
        }
    }

    private static void appendProps(StringBuilder yaml, ShardingProperties properties) {
        Map<String, String> props = properties.getProps();
        yaml.append("props:\n");
        if (props.isEmpty()) {
            yaml.append("  sql-show: false\n");
            return;
        }
        List<String> entries = new ArrayList<>();
        for (Map.Entry<String, String> entry : props.entrySet()) {
            entries.add("  " + entry.getKey() + ": " + entry.getValue());
        }
        yaml.append(String.join("\n", entries)).append('\n');
    }

    private static String algorithmName(String logicalTable, boolean forDatabase) {
        return logicalTable + (forDatabase ? "_db_algorithm" : "_table_algorithm");
    }

    private static String nullToEmpty(String value) {
        return value == null ? "" : value;
    }

    /** YAML 单引号字符串：内部的单引号需要写成两个 */
    private static String quote(String value) {
        return "'" + nullToEmpty(value).replace("'", "''") + "'";
    }
}
