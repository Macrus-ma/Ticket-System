package com.ticket.trade.metrics.order;

import com.ticket.common.sharding.config.ShardingProperties;
import com.zaxxer.hikari.HikariDataSource;
import com.zaxxer.hikari.metrics.micrometer.MicrometerMetricsTrackerFactory;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.tracing.Tracer;
import lombok.RequiredArgsConstructor;
import org.apache.shardingsphere.driver.jdbc.core.connection.ShardingSphereConnection;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import javax.sql.DataSource;
import java.sql.SQLException;

@Component
@RequiredArgsConstructor
@ConditionalOnProperty(prefix = "ticket.sharding", name = "enabled", havingValue = "true")
public class ShardPoolMetrics implements ApplicationRunner {

    private final DataSource dataSource;
    private final ShardingProperties properties;
    private final MeterRegistry registry;
    private final Tracer tracer;

    @Override
    public void run(ApplicationArguments args) throws SQLException {
        // Actuator 只能看到逻辑数据源，按实际物理池绑定，避免同一实例的多个逻辑库重复计数。
        try (var connection = dataSource.getConnection()) {
            var database = connection.unwrap(ShardingSphereConnection.class).
                    getContextManager().getDatabase(properties.getDatabaseName());
            for (DataSource pool : database.getResourceMetaData().getDataSources().values()) {
                if (pool instanceof HikariDataSource hikari && hikari.getMetricsTrackerFactory() == null) {
                    var metrics = new MicrometerMetricsTrackerFactory(registry);
                    hikari.setMetricsTrackerFactory((name, stats) ->
                            new TracedPoolMetrics(metrics.create(name, stats), tracer, name));
                }
            }
        }
    }
}
