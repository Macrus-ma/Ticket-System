package com.ticket.admin.metrics.monitor;

import org.springframework.stereotype.Component;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 业务指标历史（内存环形缓冲）。
 * <p>
 * 结构是“指标名 → 实例 → 点位”：一个业务指标在多个实例上各有一条曲线，
 * 页面既能看到单实例走势，也能对比同一指标在不同实例上的值。
 * 与 JVM 指标历史相同，重启即失、每序列最多 {@link #MAX_POINTS_PER_SERIES} 个点。
 * </p>
 */
@Component
public class BusinessMetricHistoryStore {

    /** 每个“指标 + 实例”序列保留点数 */
    public static final int MAX_POINTS_PER_SERIES = 720;

    /** 单次查询每序列最多返回的点数 */
    public static final int MAX_POINTS_RETURNED = 2000;

    /** 业务指标采样点：只有 timestamp 与 measure 值 */
    public record BusinessPoint(long timestamp, Double value) {
    }

    private final Map<String, Map<MetricHistoryStore.InstanceKey, ArrayDeque<BusinessPoint>>> series =
            new ConcurrentHashMap<>();

    /** 记录一个业务指标采样点；指标在该实例上缺失时调用方直接跳过，不会产生空序列 */
    public void append(String metricName, MetricHistoryStore.InstanceKey instanceKey, BusinessPoint point) {
        if (metricName == null || metricName.isBlank() || instanceKey == null || point == null) {
            return;
        }
        Map<MetricHistoryStore.InstanceKey, ArrayDeque<BusinessPoint>> instances =
                series.computeIfAbsent(metricName, ignored -> new ConcurrentHashMap<>());
        ArrayDeque<BusinessPoint> buffer = instances.computeIfAbsent(instanceKey, ignored -> new ArrayDeque<>());
        synchronized (buffer) {
            if (buffer.size() >= MAX_POINTS_PER_SERIES) {
                buffer.pollFirst();
            }
            buffer.addLast(point);
        }
    }

    /** 取某个指标下所有实例在时间窗口内的点位，按 serviceId、instanceId 排序 */
    public Map<MetricHistoryStore.InstanceKey, List<BusinessPoint>> history(String metricName, long sinceMillis) {
        Map<MetricHistoryStore.InstanceKey, List<BusinessPoint>> result = new LinkedHashMap<>();
        if (metricName == null) {
            return result;
        }
        Map<MetricHistoryStore.InstanceKey, ArrayDeque<BusinessPoint>> instances = series.get(metricName);
        if (instances == null) {
            return result;
        }
        instances.entrySet().stream().
                sorted(Comparator.comparing((Map.Entry<MetricHistoryStore.InstanceKey, ArrayDeque<BusinessPoint>> entry) ->
                                entry.getKey().serviceId()).
                        thenComparing(entry -> entry.getKey().instanceId())).
                forEach(entry -> result.put(entry.getKey(), since(entry.getValue(), sinceMillis)));
        return result;
    }

    /** 内存里出现过的业务指标名，和配置项合并后用于页面下拉框 */
    public Set<String> knownMetricNames() {
        return new TreeSet<>(series.keySet());
    }

    /** 清理长时间没有新数据的序列，防止实例下线后内存持续增长 */
    public void pruneExpired(long now, long retentionGraceMs) {
        long expireBefore = now - Math.max(retentionGraceMs, 0L);
        for (Map<MetricHistoryStore.InstanceKey, ArrayDeque<BusinessPoint>> instances : series.values()) {
            instances.entrySet().removeIf(entry -> isExpired(entry.getValue(), expireBefore));
        }
        // 指标下所有实例都没数据时整体移除，避免指标名无限累积
        series.entrySet().removeIf(entry -> entry.getValue().isEmpty());
    }

    private static List<BusinessPoint> since(ArrayDeque<BusinessPoint> buffer, long sinceMillis) {
        List<BusinessPoint> result = new ArrayList<>();
        synchronized (buffer) {
            for (BusinessPoint point : buffer) {
                if (point.timestamp() < sinceMillis) {
                    continue;
                }
                result.add(point);
                if (result.size() >= MAX_POINTS_RETURNED) {
                    break;
                }
            }
        }
        return result;
    }

    private static boolean isExpired(ArrayDeque<BusinessPoint> buffer, long expireBefore) {
        synchronized (buffer) {
            BusinessPoint last = buffer.peekLast();
            return last == null || last.timestamp() < expireBefore;
        }
    }
}
