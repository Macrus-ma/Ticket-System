package com.ticket.admin.service.impl.monitor;

import com.ticket.admin.metrics.monitor.BusinessMetricHistoryStore;
import com.ticket.admin.metrics.monitor.MetricHistoryStore;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 历史环形缓冲单元测试。
 * <p>没有网络与 Spring 容器，直接验证容量上限、时间窗口过滤、缺失指标与过期清理。</p>
 */
class MetricHistoryStoreTest {

    private static final long T0 = 1_800_000_000_000L;

    private static final long MINUTE = 60_000L;

    private final MetricHistoryStore store = new MetricHistoryStore();

    private final MetricHistoryStore.InstanceKey orderInstance =
            new MetricHistoryStore.InstanceKey("ticket-trade-service", "order-1");

    @Test
    @DisplayName("每实例最多保留 720 个点，超出后丢弃最旧的点")
    void shouldKeepOnlyLatestPointsPerInstance() {
        int overflow = 5;
        for (int i = 0; i < MetricHistoryStore.MAX_POINTS_PER_INSTANCE + overflow; i++) {
            store.append(orderInstance, new MetricHistoryStore.MetricPoint(T0 + i, 1.0, 0.1, "UP"));
        }

        List<MetricHistoryStore.MetricPoint> points = store.history(orderInstance, 0L);

        assertThat(points).hasSize(MetricHistoryStore.MAX_POINTS_PER_INSTANCE);
        // 最旧的 overflow 个点已被丢弃
        assertThat(points.get(0).timestamp()).isEqualTo(T0 + overflow);
        assertThat(points.get(points.size() - 1).timestamp()).
                isEqualTo(T0 + MetricHistoryStore.MAX_POINTS_PER_INSTANCE + overflow - 1);
    }

    @Test
    @DisplayName("查询按时间窗口过滤，只返回窗口内的点")
    void shouldFilterByTimeWindow() {
        store.append(orderInstance, new MetricHistoryStore.MetricPoint(T0, 10.0, 0.2, "UP"));
        store.append(orderInstance, new MetricHistoryStore.MetricPoint(T0 + MINUTE, 20.0, 0.3, "UP"));

        List<MetricHistoryStore.MetricPoint> points = store.history(orderInstance, T0 + MINUTE / 2);

        assertThat(points).singleElement().satisfies(point -> {
            assertThat(point.timestamp()).isEqualTo(T0 + MINUTE);
            assertThat(point.memoryUsedBytes()).isEqualTo(20.0);
            assertThat(point.cpuUsage()).isEqualTo(0.3);
            assertThat(point.status()).isEqualTo("UP");
        });
    }

    @Test
    @DisplayName("没有数据的实例返回空列表，指标缺失时点位仍保留但数值为 null")
    void shouldReturnEmptyForUnknownInstanceAndPreserveMissingMetrics() {
        assertThat(store.history(new MetricHistoryStore.InstanceKey("ticket-trade-service", "nobody"), 0L)).isEmpty();

        store.append(orderInstance, new MetricHistoryStore.MetricPoint(T0, null, null, "DOWN"));
        assertThat(store.history(orderInstance, 0L)).singleElement().satisfies(point -> {
            assertThat(point.memoryUsedBytes()).isNull();
            assertThat(point.cpuUsage()).isNull();
            assertThat(point.status()).isEqualTo("DOWN");
        });
    }

    @Test
    @DisplayName("实例消失超过保留时长后历史被清理，避免内存泄漏")
    void shouldPruneExpiredInstances() {
        long now = T0 + 60 * MINUTE;
        MetricHistoryStore.InstanceKey goneInstance =
                new MetricHistoryStore.InstanceKey("ticket-pay-service", "pay-gone");
        store.append(goneInstance, new MetricHistoryStore.MetricPoint(now - 11 * MINUTE, 1.0, 0.1, "UP"));
        store.append(orderInstance, new MetricHistoryStore.MetricPoint(now - MINUTE, 2.0, 0.2, "UP"));

        store.pruneExpired(now, MetricHistoryStore.RETENTION_GRACE_MS);

        assertThat(store.knownInstances()).containsExactly(orderInstance);
    }

    @Test
    @DisplayName("业务指标按 指标→实例 分组，缺失实例不产生序列")
    void shouldGroupBusinessMetricsByInstance() {
        BusinessMetricHistoryStore businessStore = new BusinessMetricHistoryStore();
        MetricHistoryStore.InstanceKey payInstance =
                new MetricHistoryStore.InstanceKey("ticket-pay-service", "pay-1");

        businessStore.append("ticket.order.create", orderInstance,
                new BusinessMetricHistoryStore.BusinessPoint(T0, 1.0));
        businessStore.append("ticket.order.create", payInstance,
                new BusinessMetricHistoryStore.BusinessPoint(T0, 2.0));
        businessStore.append("ticket.stock.deduct", orderInstance,
                new BusinessMetricHistoryStore.BusinessPoint(T0, 9.0));
        // 指标名缺失应忽略，不能产生“空指标”条目
        businessStore.append(null, orderInstance, new BusinessMetricHistoryStore.BusinessPoint(T0, 3.0));

        assertThat(businessStore.knownMetricNames()).
                containsExactly("ticket.order.create", "ticket.stock.deduct");

        Map<MetricHistoryStore.InstanceKey, List<BusinessMetricHistoryStore.BusinessPoint>> byInstance =
                businessStore.history("ticket.order.create", 0L);
        assertThat(byInstance).hasSize(2);
        assertThat(byInstance.get(orderInstance)).singleElement().
                satisfies(point -> assertThat(point.value()).isEqualTo(1.0));
        assertThat(byInstance.get(payInstance)).singleElement().
                satisfies(point -> assertThat(point.value()).isEqualTo(2.0));
    }
}
