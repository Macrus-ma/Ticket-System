package com.ticket.common.sharding.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 分库分表配置。
 * <p>
 * 设计原则：分片规则用声明式配置描述，代码里不出现任何硬编码的表名与库名，
 * 新增一张分片表只需要在 {@code ticket.sharding.tables} 里加一段，不需要改 Java。
 * </p>
 *
 * <pre>
 * ticket:
 *   sharding:
 *     enabled: true
 *     database-count: 2
 *     table-count: 4
 *     data-sources:
 *       ds_0:
 *         url: jdbc:mysql://localhost:3306/ticket_order_0?...
 *         username: ticket
 *         password: xxx
 *     tables:
 *       d_order:
 *         table-prefix: d_order_
 *         sharding-columns: user_id,order_number
 *     binding-groups:
 *       - d_order,d_order_item,d_order_ticket_user
 * </pre>
 */
@Data
@ConfigurationProperties(prefix = "ticket.sharding")
public class ShardingProperties {

    /** 是否启用分库分表；false 时退回 Spring Boot 默认单库数据源 */
    private boolean enabled;

    /** 逻辑库名，仅用于 ShardingSphere 内部标识 */
    private String databaseName = "ticket_sharding";

    /** 分库数量 */
    private int databaseCount = 2;

    /** 默认分表数量（单表规则可覆盖） */
    private int tableCount = 4;

    /** 物理库在 ShardingSphere 中的别名前缀，实际库名由 data-sources 的 key 决定 */
    private String databasePrefix = "ds_";

    /** 订单号末位基因长度：末 4 位是 user_id % 10000，可用于反推分片 */
    private int orderNumberSuffixLength = 4;

    /** 物理连接池实现 */
    private String dataSourceClassName = "com.zaxxer.hikari.HikariDataSource";

    private String driverClassName = "com.mysql.cj.jdbc.Driver";

    /** 每个物理库的连接池大小 */
    private int maximumPoolSize = 10;

    /** 物理库：key 即 ShardingSphere 里的数据源名（ds_0 / ds_1 ...） */
    private Map<String, DataSourceSpec> dataSources = new LinkedHashMap<>();

    /** 逻辑表规则：key 即逻辑表名 */
    private Map<String, TableSpec> tables = new LinkedHashMap<>();

    /**
     * 单表规则：形如 {@code ds_0.d_ticket} 的「数据源.物理表」列表。
     * 与分片表共用同一个 ShardingSphere 数据源，才能参与同一个本地事务。
     */
    private List<String> singleTables = new ArrayList<>();

    /** 单表默认数据源（仅 CREATE TABLE 时生效）；本项目的单表统一落在首个分片库 */
    private String singleDefaultDataSource = "ds_0";

    /** 绑定表组，组内表落在同一分片，避免跨库 JOIN */
    private List<String> bindingGroups = new ArrayList<>();

    /** 透传给 ShardingSphere 的全局属性，如 sql-show */
    private Map<String, String> props = new LinkedHashMap<>();

    /**
     * 单张逻辑表的实际分表数量：单表未覆盖时回落到全局 table-count。
     * 这个兜底规则在 YAML 生成与启动日志里都要用，收敛在这里避免两处各自写一遍。
     */
    public int tableCountOf(TableSpec spec) {
        return spec.getTableCount() == null ? tableCount : spec.getTableCount();
    }

    /**
     * 单张逻辑表的物理表名前缀：单表未配置时回落到「逻辑表名 + 下划线」。
     */
    public String tablePrefixOf(String logicalTable, TableSpec spec) {
        return spec.getTablePrefix() == null || spec.getTablePrefix().isBlank()
                ? logicalTable + "_" : spec.getTablePrefix();
    }

    /** 单个物理库的连接信息 */
    @Data
    public static class DataSourceSpec {

        private String url;

        private String username;

        private String password;

        private Integer maximumPoolSize;
    }

    /** 单张逻辑表的分片规则 */
    @Data
    public static class TableSpec {

        /** 物理表名前缀，如 d_order_ → d_order_0..3 */
        private String tablePrefix;

        /** 该逻辑表的分表数量，缺省用全局 table-count */
        private Integer tableCount;

        /** 参与路由的列，顺序即优先级：先匹配到的列决定分片 */
        private List<String> shardingColumns = new ArrayList<>();
    }
}
