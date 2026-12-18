package com.ticket.common.sharding.algorithm;

import org.apache.shardingsphere.sharding.api.sharding.complex.ComplexKeysShardingValue;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;

class CompositeModShardingAlgorithmTest {

    private static final List<String> TABLES = List.of("d_order_0", "d_order_1", "d_order_2", "d_order_3");
    private static final List<String> DATABASES = List.of("ds_0", "ds_1");

    @Test
    @DisplayName("用户、订单号、外部订单号使用同一分片基因")
    void routesUserOrderAndPaymentWithSameGene() {
        var tables = algorithm("table");
        var databases = algorithm("database");
        for (var value : List.of(input("user_id", 123_005L),
                input("order_number", "8193603005"), input("out_order_no", "P8193603005"))) {
            assertEquals(Set.of("d_order_1"), Set.copyOf(tables.doSharding(TABLES, value)));
            assertEquals(Set.of("ds_1"), Set.copyOf(databases.doSharding(DATABASES, value)));
        }
    }

    @Test
    @DisplayName("IN 查询路由到所有匹配分片")
    void routesInQueryToAllMatchingShards() {
        var orders = input("order_number", "1000006", "1000003", "1000007");
        assertEquals(Set.of("d_order_2", "d_order_3"), Set.copyOf(algorithm("table").doSharding(TABLES, orders)));
        assertEquals(Set.copyOf(DATABASES), Set.copyOf(algorithm("database").doSharding(DATABASES, orders)));
    }

    @Test
    @DisplayName("没有可用分片键时广播查询")
    void broadcastsQueriesWithoutAnUsableKey() {
        var algorithm = algorithm("table");
        assertEquals(TABLES, algorithm.doSharding(TABLES, input("status", 1)));
        assertEquals(TABLES, algorithm.doSharding(TABLES, input("order_number", "1000003", "invalid")));
    }

    private CompositeModShardingAlgorithm algorithm(String target) {
        Properties properties = new Properties();
        properties.setProperty("target", target);
        properties.setProperty("table-prefix", "d_order_");
        var algorithm = new CompositeModShardingAlgorithm();
        algorithm.init(properties);
        return algorithm;
    }

    private ComplexKeysShardingValue<Comparable<?>> input(String column, Comparable<?>... values) {
        Map<String, Collection<Comparable<?>>> keys = Map.of(column, List.of(values));
        return new ComplexKeysShardingValue<>("d_order", keys, Map.of());
    }
}
