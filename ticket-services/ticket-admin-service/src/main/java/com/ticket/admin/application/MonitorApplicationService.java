package com.ticket.admin.application;

import com.ticket.admin.infrastructure.config.AdminProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.cloud.client.ServiceInstance;
import org.springframework.cloud.client.discovery.DiscoveryClient;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 监控聚合服务：从 Eureka 拿服务实例，再逐个拉取 actuator 健康、JVM 指标与业务指标。
 * <p>
 * 结果做短暂缓存（半个巡检周期），避免多个页面/多个调用方同时触发大量 HTTP 请求；
 * 手动刷新接口强制重新拉取。
 * </p>
 * <p>
 * 每轮刷新同时完成三件事（都在同一个 synchronized 方法内，保证一轮只有一个时间点）：
 * 1）更新当前快照；2）把每个实例的指标点写入内存历史；3）驱动告警状态机产生事件。
 * 历史与告警都在内存里，重启即失，详见 {@link MetricHistoryStore} / {@link AlertEventStore}。
 * </p>
 */
@Service
public class MonitorApplicationService {

    private static final Logger log = LoggerFactory.getLogger(MonitorApplicationService.class);

    private static final ParameterizedTypeReference<Map<String, Object>> MAP_TYPE =
            new ParameterizedTypeReference<>() {
            };

    private static final DateTimeFormatter TIME_FORMATTER = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    /** 历史查询默认窗口（分钟） */
    private static final int DEFAULT_WINDOW_MINUTES = 30;

    /** 历史查询最大窗口（分钟）：24 小时 */
    private static final int MAX_WINDOW_MINUTES = 24 * 60;

    private final DiscoveryClient discoveryClient;

    private final RestClient restClient;

    private final AdminProperties properties;

    private final MetricHistoryStore metricHistoryStore;

    private final BusinessMetricHistoryStore businessMetricHistoryStore;

    private final AlertEventStore alertEventStore;

    /** 告警状态机是纯逻辑类，配置只影响“实例消失后保留几轮状态” */
    private final AlertStateMachine alertStateMachine;

    private final AtomicReference<Summary> snapshot = new AtomicReference<>(Summary.empty());

    private volatile long lastRefreshAt;

    public MonitorApplicationService(DiscoveryClient discoveryClient, RestClient restClient, AdminProperties properties,
                                     MetricHistoryStore metricHistoryStore,
                                     BusinessMetricHistoryStore businessMetricHistoryStore,
                                     AlertEventStore alertEventStore) {
        this.discoveryClient = discoveryClient;
        this.restClient = restClient;
        this.properties = properties;
        this.metricHistoryStore = metricHistoryStore;
        this.businessMetricHistoryStore = businessMetricHistoryStore;
        this.alertEventStore = alertEventStore;
        this.alertStateMachine = new AlertStateMachine(properties.getAlertAbsenceTolerance());
    }

    /** 读快照；缓存过期或 forceRefresh 时重新拉取 */
    public Summary snapshot(boolean forceRefresh) {
        long now = System.currentTimeMillis();
        if (forceRefresh || now - lastRefreshAt > Math.max(properties.getCheckIntervalMs() / 2, 2_000L)) {
            refresh();
        }
        return snapshot.get();
    }

    /**
     * 主动刷新：单线程串行执行，避免并发刷新把下游 actuator 打满。
     * <p>
     * 方法自身兜底所有 RuntimeException：刷新失败只降级为“保留上一轮快照 + 打日志”，
     * 绝不把异常抛给 HTTP 接口（否则页面会直接 500）。
     * </p>
     */
    public synchronized void refresh() {
        long startedAt = System.currentTimeMillis();
        try {
            doRefresh(startedAt);
        } catch (RuntimeException e) {
            // 兜底：正常路径上的异常都在更细粒度处处理了，这里防止编程错误打挂接口
            lastRefreshAt = startedAt;
            log.error("监控刷新失败，保留上一轮快照：{}", e.getMessage(), e);
        }
    }

    private void doRefresh(long now) {
        List<ServiceStatus> services = new ArrayList<>();
        List<AlertStateMachine.InstanceSnapshot> alertInput = new ArrayList<>();
        boolean registryAvailable = true;
        try {
            List<String> serviceIds = discoveryClient.getServices().stream().sorted().toList();
            for (String serviceId : serviceIds) {
                List<ServiceInstance> instances = discoveryClient.getInstances(serviceId);
                if (instances.isEmpty()) {
                    services.add(new ServiceStatus(serviceId, 0, 0, 0, List.of()));
                    continue;
                }
                List<InstanceStatus> instanceStatuses = new ArrayList<>(instances.size());
                int up = 0;
                int down = 0;
                for (ServiceInstance instance : instances) {
                    Inspected inspected = inspect(serviceId, instance);
                    InstanceStatus status = inspected.status();
                    instanceStatuses.add(status);
                    if ("UP".equals(status.status())) {
                        up++;
                    } else if ("DOWN".equals(status.status())) {
                        down++;
                    }

                    MetricHistoryStore.InstanceKey key =
                            new MetricHistoryStore.InstanceKey(serviceId, status.instanceId());
                    metricHistoryStore.append(key, new MetricHistoryStore.MetricPoint(
                            now, inspected.memoryUsedBytes(), inspected.cpuUsage(), status.status()));
                    inspected.businessValues().forEach((metricName, value) -> businessMetricHistoryStore.append(
                            metricName, key,
                            new BusinessMetricHistoryStore.BusinessPoint(now, value)));
                    alertInput.add(new AlertStateMachine.InstanceSnapshot(
                            serviceId, status.instanceId(), status.status(), status.detail()));
                }
                services.add(new ServiceStatus(serviceId, instances.size(), up, down, instanceStatuses));
            }
        } catch (RuntimeException e) {
            // Eureka 不可用时返回空列表，页面提示“注册中心不可达”，不影响监控中心自身存活；
            // 本轮跳过告警判定与历史清理，避免把注册中心抖动误判成“全部实例恢复/消失”。
            registryAvailable = false;
            services = new ArrayList<>();
            log.warn("拉取服务实例失败，Eureka 可能不可达，本轮返回空快照并跳过告警判定：{}", e.getMessage());
        }

        Summary summary = new Summary(
                services.size(),
                services.stream().mapToInt(ServiceStatus::instanceCount).sum(),
                services.stream().mapToInt(ServiceStatus::upCount).sum(),
                services.stream().mapToInt(ServiceStatus::downCount).sum(),
                nowText(),
                services);
        snapshot.set(summary);
        lastRefreshAt = System.currentTimeMillis();

        if (registryAvailable) {
            // 只在拿到完整实例列表时判定告警：否则“实例消失”会被状态机当成普通缺席，
            // 恢复后可能触发错误的 RECOVERY；历史清理同理，等注册中心恢复后再做。
            List<AlertEvent> events = alertStateMachine.evaluate(alertInput, now);
            alertEventStore.record(events);
            metricHistoryStore.pruneExpired(now, MetricHistoryStore.RETENTION_GRACE_MS);
            businessMetricHistoryStore.pruneExpired(now, MetricHistoryStore.RETENTION_GRACE_MS);
        }
    }

    private Inspected inspect(String serviceId, ServiceInstance instance) {
        String baseUrl = instance.getUri().toString();
        String instanceId = instanceIdOf(instance);
        try {
            Map<String, Object> health = restClient.get()
                    .uri(baseUrl + properties.getHealthPath())
                    .retrieve()
                    .body(MAP_TYPE);
            String status = health == null ? "UNKNOWN" : String.valueOf(health.getOrDefault("status", "UNKNOWN"));
            // metric() 返回的是原始 measure 值：jvm.memory.used 单位是字节
            Optional<Double> memoryBytes = metric(baseUrl, properties.getMemoryMetric());
            Optional<Double> cpu = metric(baseUrl, properties.getCpuMetric());
            String detail = buildDetail(memoryBytes, cpu);
            Map<String, Double> businessValues = collectBusinessMetrics(baseUrl, instanceId);
            // Inspected 用 Double 承接“指标缺失”，与 MetricPoint 的 null=缺失契约保持一致
            return new Inspected(
                    new InstanceStatus(serviceId, instanceId, instance.getHost(), instance.getPort(), status, detail),
                    memoryBytes.orElse(null), cpu.orElse(null), businessValues);
        } catch (RuntimeException e) {
            // 单个实例不可达只影响它自己，不能中断整轮聚合；历史里仍记一个 DOWN 点，走势图能看到断点
            return new Inspected(
                    new InstanceStatus(serviceId, instanceId, instance.getHost(), instance.getPort(),
                            "DOWN", "actuator 不可达：" + e.getMessage()),
                    null, null, Map.of());
        }
    }

    /**
     * 抓取配置的业务指标；缺失（端点未暴露、指标尚未产生、超时）一律忽略并打 debug 日志。
     * 业务指标是“有则更好”的观测数据，不能因为它影响实例状态判定。
     */
    private Map<String, Double> collectBusinessMetrics(String baseUrl, String instanceId) {
        List<String> metricNames = properties.getBusinessMetrics();
        if (metricNames == null || metricNames.isEmpty()) {
            return Map.of();
        }
        Map<String, Double> values = new LinkedHashMap<>();
        for (String metricName : metricNames) {
            if (metricName == null || metricName.isBlank()) {
                continue;
            }
            Optional<Double> value = metric(baseUrl, metricName);
            if (value.isEmpty()) {
                log.debug("业务指标 {} 在实例 {} 上缺失，跳过本轮采集", metricName, instanceId);
                continue;
            }
            values.put(metricName, value.get());
        }
        return values;
    }

    /**
     * 抓取单个指标端点并解析 measure 值。
     * 端点未开放、指标尚未产生、响应结构不符时返回 {@link Optional#empty()}：
     * 这些都是“配置了但没数据”的可选观测数据，不属于故障，因此不抛异常、不中断整轮巡检。
     */
    private Optional<Double> metric(String baseUrl, String metricName) {
        if (metricName == null || metricName.isBlank()) {
            return Optional.empty();
        }
        String path = properties.getMetricsPath().replace("{metric}", metricName);
        try {
            Map<String, Object> body = restClient.get().uri(baseUrl + path).retrieve().body(MAP_TYPE);
            if (body == null) {
                return Optional.empty();
            }
            Object measurements = body.get("measurements");
            if (measurements instanceof List<?> list && !list.isEmpty() && list.get(0) instanceof Map<?, ?> first) {
                Object value = first.get("value");
                return value instanceof Number number ? Optional.of(number.doubleValue()) : Optional.empty();
            }
            // measure 缺失属于“配置了但没数据”，降级为不记录该点，不属于故障
            log.debug("指标 {} 无 measurements 数据（{}）", metricName, baseUrl);
            return Optional.empty();
        } catch (RuntimeException e) {
            // 指标端点可能未开放，属于可选项，缺失不报错
            log.debug("采集指标 {} 失败（{}）：{}", metricName, baseUrl, e.getMessage());
            return Optional.empty();
        }
    }

    /** 把可选的 JVM 指标拼成单行详情，两个都缺失时为空串 */
    private static String buildDetail(Optional<Double> memoryBytes, Optional<Double> cpu) {
        List<String> parts = new ArrayList<>();
        memoryBytes.ifPresent(value -> parts.add(String.format("内存 %.1fMB", value / 1024 / 1024)));
        cpu.ifPresent(value -> parts.add(String.format("CPU %.1f%%", value * 100)));
        return String.join("，", parts);
    }

    /** 实例 ID 缺失时用 host:port 兜底，避免多个实例共用同一个 "null" 键 */
    private static String instanceIdOf(ServiceInstance instance) {
        String instanceId = instance.getInstanceId();
        if (instanceId == null || instanceId.isBlank()) {
            return instance.getHost() + ":" + instance.getPort();
        }
        return instanceId;
    }

    // ---------------- 历史/告警查询 ----------------

    /**
     * 按实例返回时间窗口内的指标历史。
     * <p>
     * 实例集合以当前快照为准（快照里刚注册、还没采到点的实例返回空数组）；
     * 注册中心短暂不可达、快照为空时，用内存里已知的实例兜底，页面不至于整块空白。
     * </p>
     *
     * @param minutes   时间窗口（分钟），<=0 时取默认 30，上限 1440
     * @param serviceId 可选，只返回某个服务
     */
    public HistoryView history(Integer minutes, String serviceId) {
        int windowMinutes = clampWindowMinutes(minutes);
        long since = System.currentTimeMillis() - windowMinutes * 60_000L;
        Summary current = snapshot(false);

        Map<String, InstanceHistory> merged = new TreeMap<>();
        for (ServiceStatus service : current.services()) {
            if (!matchesService(serviceId, service.serviceId())) {
                continue;
            }
            for (InstanceStatus instance : service.instances()) {
                String key = lifecycleKey(service.serviceId(), instance.instanceId());
                merged.putIfAbsent(key, new InstanceHistory(service.serviceId(), instance.instanceId(),
                        metricHistoryStore.history(
                                new MetricHistoryStore.InstanceKey(service.serviceId(), instance.instanceId()), since)));
            }
        }
        if (merged.isEmpty()) {
            for (MetricHistoryStore.InstanceKey key : metricHistoryStore.knownInstances()) {
                if (!matchesService(serviceId, key.serviceId())) {
                    continue;
                }
                merged.putIfAbsent(lifecycleKey(key.serviceId(), key.instanceId()), new InstanceHistory(
                        key.serviceId(), key.instanceId(), metricHistoryStore.history(key, since)));
            }
        }
        return new HistoryView(nowText(), windowMinutes, List.copyOf(merged.values()));
    }

    /**
     * 最近告警事件（最新的在前）。
     *
     * @param limit 条数上限，1 ~ 200
     */
    public List<AlertEvent> alerts(int limit) {
        return alertEventStore.recent(limit);
    }

    /**
     * 业务指标最近点位：metricName → 每实例一组点位。
     * <p>
     * 配置了但还没有数据的指标也会出现在结果里（instances 为空数组），方便页面下拉框提前展示；
     * 单个实例上缺失的指标不会出现在该实例的点位里。
     * </p>
     */
    public BusinessView business(Integer minutes) {
        int windowMinutes = clampWindowMinutes(minutes);
        long since = System.currentTimeMillis() - windowMinutes * 60_000L;

        Set<String> metricNames = new TreeSet<>();
        List<String> configured = properties.getBusinessMetrics();
        if (configured != null) {
            configured.stream().filter(name -> name != null && !name.isBlank()).forEach(metricNames::add);
        }
        metricNames.addAll(businessMetricHistoryStore.knownMetricNames());

        List<BusinessMetricSeries> metrics = new ArrayList<>(metricNames.size());
        for (String metricName : metricNames) {
            Map<MetricHistoryStore.InstanceKey, List<BusinessMetricHistoryStore.BusinessPoint>> byInstance =
                    businessMetricHistoryStore.history(metricName, since);
            List<BusinessInstanceSeries> instances = new ArrayList<>(byInstance.size());
            byInstance.forEach((key, points) -> {
                // 缺失指标的实例忽略，不返回空序列，避免前端画出无意义的空图
                if (!points.isEmpty()) {
                    instances.add(new BusinessInstanceSeries(key.serviceId(), key.instanceId(), points));
                }
            });
            metrics.add(new BusinessMetricSeries(metricName, instances));
        }
        return new BusinessView(nowText(), windowMinutes, metrics);
    }

    private static int clampWindowMinutes(Integer minutes) {
        if (minutes == null || minutes <= 0) {
            return DEFAULT_WINDOW_MINUTES;
        }
        return Math.min(minutes, MAX_WINDOW_MINUTES);
    }

    private static boolean matchesService(String filter, String serviceId) {
        return filter == null || filter.isBlank() || filter.equals(serviceId);
    }

    private static String lifecycleKey(String serviceId, String instanceId) {
        return serviceId + "|" + instanceId;
    }

    private static String nowText() {
        return LocalDateTime.now().format(TIME_FORMATTER);
    }

    /** 一次实例采集的中间结果：状态 + 历史需要的原始指标值 */
    private record Inspected(InstanceStatus status, Double memoryUsedBytes, Double cpuUsage,
                             Map<String, Double> businessValues) {
    }

    /** 单个实例状态（带所属服务名，便于页面分组与告警拼接） */
    public record InstanceStatus(String serviceId, String instanceId, String host, int port,
                                 String status, String detail) {
    }

    /** 单个服务状态 */
    public record ServiceStatus(String serviceId, int instanceCount, int upCount, int downCount,
                                List<InstanceStatus> instances) {
    }

    /** 全量快照 */
    public record Summary(int serviceCount, int instanceCount, int upCount, int downCount,
                          String generatedAt, List<ServiceStatus> services) {

        static Summary empty() {
            return new Summary(0, 0, 0, 0, "", List.of());
        }

        /** 不可用实例清单，供告警拼接消息 */
        public List<InstanceStatus> downInstances() {
            List<InstanceStatus> down = new ArrayList<>();
            for (ServiceStatus service : services) {
                service.instances().stream()
                        .filter(instance -> !"UP".equals(instance.status()))
                        .forEach(down::add);
            }
            down.sort(Comparator.comparing(InstanceStatus::serviceId));
            return down;
        }
    }

    /** 单实例指标历史 */
    public record InstanceHistory(String serviceId, String instanceId, List<MetricHistoryStore.MetricPoint> points) {
    }

    /** /history 响应 */
    public record HistoryView(String generatedAt, int minutes, List<InstanceHistory> instances) {
    }

    /** 单实例业务指标序列 */
    public record BusinessInstanceSeries(String serviceId, String instanceId,
                                         List<BusinessMetricHistoryStore.BusinessPoint> points) {
    }

    /** 单个业务指标（含各实例序列） */
    public record BusinessMetricSeries(String metricName, List<BusinessInstanceSeries> instances) {
    }

    /** /business 响应 */
    public record BusinessView(String generatedAt, int minutes, List<BusinessMetricSeries> metrics) {
    }
}
