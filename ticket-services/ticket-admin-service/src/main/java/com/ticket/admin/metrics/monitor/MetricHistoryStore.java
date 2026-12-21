package com.ticket.admin.metrics.monitor;

import org.springframework.stereotype.Component;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 实例指标历史（内存环形缓冲）。
 * <p>
 * 为什么不用 Prometheus / Micrometer Registry 持久化历史：
 * 当前项目是 Spring Boot 4.1.3，Prometheus 客户端与 Boot 4 的版本矩阵尚未稳定匹配，
 * 引入后有启动失败风险；而且监控中心是内网单机部署，再搭一套 TSDB 的部署成本远大于收益。
 * 这里只保留“最近一段时间的走势”给页面看，重启即失，是明确接受的取舍。
 * </p>
 * <p>
 * 容量：每个实例固定保留最近 {@link #MAX_POINTS_PER_INSTANCE} 个点（默认 60s 巡检约 12 小时）。
 * 实例从注册中心消失后，历史最多再保留 {@link #RETENTION_GRACE_MS} 毫秒即被清理，
 * 既能容忍 Eureka 短暂抖动，也不会因为实例频繁上下线造成内存泄漏。
 * </p>
 * <p>线程安全：外层 ConcurrentHashMap，单个 ArrayDeque 的读写都锁在 deque 自身上，
 * 锁粒度只覆盖一个实例的缓冲，不影响其他实例。</p>
 */
@Component
public class MetricHistoryStore {

    /** 每实例保留点数；720 个点 ≈ 12 小时（60s 巡检一次） */
    public static final int MAX_POINTS_PER_INSTANCE = 720;

    /** 单次查询每实例最多返回的点数，避免查询窗口调大后一次响应过大 */
    public static final int MAX_POINTS_PER_INSTANCE_RETURNED = 2000;

    /** 实例消失后历史保留时长（毫秒）：容忍短暂的注册中心抖动 */
    public static final long RETENTION_GRACE_MS = 10 * 60 * 1000L;

    /** 实例唯一键；用 record 作为 Map key，避免字符串拼接后再解析 */
    public record InstanceKey(String serviceId, String instanceId) {
    }

    /**
     * 一个历史采样点。
     *
     * @param memoryUsedBytes JVM 已用内存（字节），指标缺失时为 null
     * @param cpuUsage        CPU 使用率（0~1），指标缺失时为 null
     * @param status          采集时刻的实例状态
     */
    public record MetricPoint(long timestamp, Double memoryUsedBytes, Double cpuUsage, String status) {
    }

    private final Map<InstanceKey, ArrayDeque<MetricPoint>> histories = new ConcurrentHashMap<>();

    /** 记录一个采样点，超出容量时丢弃最旧的点 */
    public void append(InstanceKey key, MetricPoint point) {
        if (key == null || point == null) {
            return;
        }
        ArrayDeque<MetricPoint> buffer = histories.computeIfAbsent(key, ignored -> new ArrayDeque<>());
        synchronized (buffer) {
            if (buffer.size() >= MAX_POINTS_PER_INSTANCE) {
                buffer.pollFirst();
            }
            buffer.addLast(point);
        }
    }

    /** 按实例取历史点位，只返回 timestamp >= sinceMillis 的部分，结果按时间升序 */
    public List<MetricPoint> history(InstanceKey key, long sinceMillis) {
        if (key == null) {
            return List.of();
        }
        ArrayDeque<MetricPoint> buffer = histories.get(key);
        if (buffer == null) {
            return List.of();
        }
        List<MetricPoint> result = new ArrayList<>();
        synchronized (buffer) {
            for (MetricPoint point : buffer) {
                if (point.timestamp() < sinceMillis) {
                    continue;
                }
                result.add(point);
                if (result.size() >= MAX_POINTS_PER_INSTANCE_RETURNED) {
                    break;
                }
            }
        }
        return result;
    }

    /** 当前内存里还有历史的实例，用于注册中心短暂不可达时页面兜底展示 */
    public Set<InstanceKey> knownInstances() {
        return Set.copyOf(histories.keySet());
    }

    /** 清理长时间没有新数据（实例已消失）的历史，防止内存泄漏 */
    public void pruneExpired(long now, long retentionGraceMs) {
        long expireBefore = now - Math.max(retentionGraceMs, 0L);
        histories.entrySet().removeIf(entry -> isExpired(entry.getValue(), expireBefore));
    }

    private static boolean isExpired(ArrayDeque<MetricPoint> buffer, long expireBefore) {
        synchronized (buffer) {
            MetricPoint last = buffer.peekLast();
            return last == null || last.timestamp() < expireBefore;
        }
    }
}
