package com.ticket.common.sharding.config;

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

    /** 绑定表组，组内表落在同一分片，避免跨库 JOIN */
    private List<String> bindingGroups = new ArrayList<>();

    /** 透传给 ShardingSphere 的全局属性，如 sql-show */
    private Map<String, String> props = new LinkedHashMap<>();

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public String getDatabaseName() {
        return databaseName;
    }

    public void setDatabaseName(String databaseName) {
        this.databaseName = databaseName;
    }

    public int getDatabaseCount() {
        return databaseCount;
    }

    public void setDatabaseCount(int databaseCount) {
        this.databaseCount = databaseCount;
    }

    public int getTableCount() {
        return tableCount;
    }

    public void setTableCount(int tableCount) {
        this.tableCount = tableCount;
    }

    public String getDatabasePrefix() {
        return databasePrefix;
    }

    public void setDatabasePrefix(String databasePrefix) {
        this.databasePrefix = databasePrefix;
    }

    public int getOrderNumberSuffixLength() {
        return orderNumberSuffixLength;
    }

    public void setOrderNumberSuffixLength(int orderNumberSuffixLength) {
        this.orderNumberSuffixLength = orderNumberSuffixLength;
    }

    public String getDataSourceClassName() {
        return dataSourceClassName;
    }

    public void setDataSourceClassName(String dataSourceClassName) {
        this.dataSourceClassName = dataSourceClassName;
    }

    public String getDriverClassName() {
        return driverClassName;
    }

    public void setDriverClassName(String driverClassName) {
        this.driverClassName = driverClassName;
    }

    public int getMaximumPoolSize() {
        return maximumPoolSize;
    }

    public void setMaximumPoolSize(int maximumPoolSize) {
        this.maximumPoolSize = maximumPoolSize;
    }

    public Map<String, DataSourceSpec> getDataSources() {
        return dataSources;
    }

    public void setDataSources(Map<String, DataSourceSpec> dataSources) {
        this.dataSources = dataSources;
    }

    public Map<String, TableSpec> getTables() {
        return tables;
    }

    public void setTables(Map<String, TableSpec> tables) {
        this.tables = tables;
    }

    public List<String> getBindingGroups() {
        return bindingGroups;
    }

    public void setBindingGroups(List<String> bindingGroups) {
        this.bindingGroups = bindingGroups;
    }

    public Map<String, String> getProps() {
        return props;
    }

    public void setProps(Map<String, String> props) {
        this.props = props;
    }

    /** 单个物理库的连接信息 */
    public static class DataSourceSpec {

        private String url;

        private String username;

        private String password;

        private Integer maximumPoolSize;

        public String getUrl() {
            return url;
        }

        public void setUrl(String url) {
            this.url = url;
        }

        public String getUsername() {
            return username;
        }

        public void setUsername(String username) {
            this.username = username;
        }

        public String getPassword() {
            return password;
        }

        public void setPassword(String password) {
            this.password = password;
        }

        public Integer getMaximumPoolSize() {
            return maximumPoolSize;
        }

        public void setMaximumPoolSize(Integer maximumPoolSize) {
            this.maximumPoolSize = maximumPoolSize;
        }
    }

    /** 单张逻辑表的分片规则 */
    public static class TableSpec {

        /** 物理表名前缀，如 d_order_ → d_order_0..3 */
        private String tablePrefix;

        /** 该逻辑表的分表数量，缺省用全局 table-count */
        private Integer tableCount;

        /** 参与路由的列，顺序即优先级：先匹配到的列决定分片 */
        private List<String> shardingColumns = new ArrayList<>();

        public String getTablePrefix() {
            return tablePrefix;
        }

        public void setTablePrefix(String tablePrefix) {
            this.tablePrefix = tablePrefix;
        }

        public Integer getTableCount() {
            return tableCount;
        }

        public void setTableCount(Integer tableCount) {
            this.tableCount = tableCount;
        }

        public List<String> getShardingColumns() {
            return shardingColumns;
        }

        public void setShardingColumns(List<String> shardingColumns) {
            this.shardingColumns = shardingColumns;
        }
    }
}
