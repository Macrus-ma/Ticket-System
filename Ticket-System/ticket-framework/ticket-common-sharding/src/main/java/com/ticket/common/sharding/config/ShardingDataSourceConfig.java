package com.ticket.common.sharding.config;

import com.ticket.common.sharding.yaml.ShardingYamlBuilder;
import org.apache.shardingsphere.driver.api.yaml.YamlShardingSphereDataSourceFactory;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import javax.sql.DataSource;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.util.Map;

/**
 * 分库分表数据源装配。
 * <p>
 * 只有 {@code ticket.sharding.enabled=true} 时才生效：Bean 先于 Spring Boot 的
 * {@code DataSourceAutoConfiguration} 注册，后者检测到已有 DataSource 会自动退让，
 * 因此单库 profile 与分片 profile 可以共存，不需要改任何 Mapper 代码。
 * </p>
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(ShardingProperties.class)
@ConditionalOnProperty(prefix = "ticket.sharding", name = "enabled", havingValue = "true")
public class ShardingDataSourceConfig {

    private static final Logger log = LoggerFactory.getLogger(ShardingDataSourceConfig.class);

    @Bean
    public DataSource dataSource(ShardingProperties properties) throws SQLException, IOException {
        String yaml = ShardingYamlBuilder.build(properties);
        if (log.isDebugEnabled()) {
            log.debug("ShardingSphere 规则：\n{}", yaml);
        }
        DataSource dataSource = YamlShardingSphereDataSourceFactory.createDataSource(yaml.getBytes(StandardCharsets.UTF_8));
        logTopology(properties);
        return dataSource;
    }

    private void logTopology(ShardingProperties properties) {
        log.info("ShardingSphere 分库分表已启用：{} 个物理库 × 每逻辑表 {} 张分表，绑定组 {}",
                properties.getDataSources().size(), properties.getTableCount(),
                properties.getBindingGroups().isEmpty() ? "-" : String.join(" | ", properties.getBindingGroups()));
        for (Map.Entry<String, ShardingProperties.TableSpec> entry : properties.getTables().entrySet()) {
            ShardingProperties.TableSpec spec = entry.getValue();
            int tableCount = spec.getTableCount() == null ? properties.getTableCount() : spec.getTableCount();
            String prefix = spec.getTablePrefix() == null || spec.getTablePrefix().isBlank()
                    ? entry.getKey() + "_" : spec.getTablePrefix();
            log.info("  逻辑表 {} → {}{}..{}{} ，分片列 {}",
                    entry.getKey(), prefix, 0, prefix, tableCount - 1, String.join(",", spec.getShardingColumns()));
        }
    }
}
