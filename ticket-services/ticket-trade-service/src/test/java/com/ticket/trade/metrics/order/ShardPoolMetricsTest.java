package com.ticket.trade.metrics.order;

import com.ticket.common.sharding.config.ShardingProperties;
import com.zaxxer.hikari.HikariDataSource;
import com.zaxxer.hikari.metrics.micrometer.MicrometerMetricsTrackerFactory;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.apache.shardingsphere.driver.jdbc.core.connection.ShardingSphereConnection;
import org.apache.shardingsphere.infra.metadata.database.resource.node.StorageNode;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ShardPoolMetricsTest {
    @Test
    void bindsPhysicalPoolsOnceAndClosesLogicalConnection() throws Exception {
        DataSource source = mock();
        var connection = mock(ShardingSphereConnection.class, RETURNS_DEEP_STUBS);
        when(source.getConnection()).thenReturn(connection);
        when(connection.unwrap(ShardingSphereConnection.class)).thenReturn(connection);
        ShardingProperties props = new ShardingProperties();
        props.setDatabaseName("test");
        var registry = new SimpleMeterRegistry();
        try (var pool = new HikariDataSource(); var configured = new HikariDataSource()) {
            var tracker = new MicrometerMetricsTrackerFactory(registry);
            configured.setMetricsTrackerFactory(tracker);
            when(connection.getContextManager().getDatabase("test").getResourceMetaData().getDataSources()).
                    thenReturn(Map.of(new StorageNode("ds_0"), pool,
                            new StorageNode("ds_1"), configured, new StorageNode("other"), source));
            new ShardPoolMetrics(source, props, registry, io.micrometer.tracing.Tracer.NOOP).run(null);
            assertInstanceOf(TracedPoolMetrics.class,
                    pool.getMetricsTrackerFactory().create("test", mock()));
            assertSame(tracker, configured.getMetricsTrackerFactory());
            verify(connection).close();
        }
    }
}
