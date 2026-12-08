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
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 监控聚合服务：从 Eureka 拿服务实例，再逐个拉取 actuator 健康与关键指标。
 * <p>
 * 结果做短暂缓存（半个巡检周期），避免多个页面/多个调用方同时触发大量 HTTP 请求；
 * 手动刷新接口强制重新拉取。
 * </p>
 */
@Service
public class MonitorApplicationService {

    private static final Logger log = LoggerFactory.getLogger(MonitorApplicationService.class);

    private static final ParameterizedTypeReference<Map<String, Object>> MAP_TYPE =
            new ParameterizedTypeReference<>() {
            };

    private final DiscoveryClient discoveryClient;

    private final RestClient restClient;

    private final AdminProperties properties;

    private final AtomicReference<Summary> snapshot = new AtomicReference<>(Summary.empty());

    private volatile long lastRefreshAt;

    public MonitorApplicationService(DiscoveryClient discoveryClient, RestClient restClient, AdminProperties properties) {
        this.discoveryClient = discoveryClient;
        this.restClient = restClient;
        this.properties = properties;
    }

    /** 读快照；缓存过期或 forceRefresh 时重新拉取 */
    public Summary snapshot(boolean forceRefresh) {
        long now = System.currentTimeMillis();
        if (forceRefresh || now - lastRefreshAt > Math.max(properties.getCheckIntervalMs() / 2, 2_000L)) {
            refresh();
        }
        return snapshot.get();
    }

    /** 主动刷新：单线程串行执行，避免并发刷新把下游 actuator 打满 */
    public synchronized void refresh() {
        List<ServiceStatus> services = new ArrayList<>();
        try {
            List<String> serviceIds = discoveryClient.getServices().stream().sorted().toList();
            for (String serviceId : serviceIds) {
                List<ServiceInstance> instances = discoveryClient.getInstances(serviceId);
                if (instances == null || instances.isEmpty()) {
                    services.add(new ServiceStatus(serviceId, 0, 0, 0, List.of()));
                    continue;
                }
                List<InstanceStatus> instanceStatuses = new ArrayList<>(instances.size());
                int up = 0;
                int down = 0;
                for (ServiceInstance instance : instances) {
                    InstanceStatus status = inspect(serviceId, instance);
                    instanceStatuses.add(status);
                    if ("UP".equals(status.status())) {
                        up++;
                    } else if ("DOWN".equals(status.status())) {
                        down++;
                    }
                }
                services.add(new ServiceStatus(serviceId, instances.size(), up, down, instanceStatuses));
            }
        } catch (RuntimeException e) {
            // Eureka 不可用时返回空列表，页面提示“注册中心不可达”，不影响监控中心自身存活
            log.warn("拉取服务实例失败，Eureka 可能不可达：{}", e.getMessage());
        }
        Summary summary = new Summary(
                services.size(),
                services.stream().mapToInt(ServiceStatus::instanceCount).sum(),
                services.stream().mapToInt(ServiceStatus::upCount).sum(),
                services.stream().mapToInt(ServiceStatus::downCount).sum(),
                LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")),
                services);
        snapshot.set(summary);
        lastRefreshAt = System.currentTimeMillis();
    }

    private InstanceStatus inspect(String serviceId, ServiceInstance instance) {
        String baseUrl = instance.getUri().toString();
        try {
            Map<String, Object> health = restClient.get()
                    .uri(baseUrl + properties.getHealthPath())
                    .retrieve()
                    .body(MAP_TYPE);
            String status = health == null ? "UNKNOWN" : String.valueOf(health.getOrDefault("status", "UNKNOWN"));
            Double memoryMb = metric(baseUrl, properties.getMemoryMetric());
            Double cpu = metric(baseUrl, properties.getCpuMetric());
            String detail = memoryMb == null ? "" : String.format("内存 %.1fMB", memoryMb / 1024 / 1024);
            if (cpu != null) {
                detail = detail.isBlank()
                        ? String.format("CPU %.1f%%", cpu * 100)
                        : detail + String.format("，CPU %.1f%%", cpu * 100);
            }
            return new InstanceStatus(serviceId, instance.getInstanceId(), instance.getHost(), instance.getPort(),
                    status, detail);
        } catch (RuntimeException e) {
            // 单个实例不可达只影响它自己，不能中断整轮聚合
            return new InstanceStatus(serviceId, instance.getInstanceId(), instance.getHost(), instance.getPort(),
                    "DOWN", "actuator 不可达：" + e.getMessage());
        }
    }

    private Double metric(String baseUrl, String metricName) {
        if (metricName == null || metricName.isBlank()) {
            return null;
        }
        String path = properties.getMetricsPath().replace("{metric}", metricName);
        try {
            Map<String, Object> body = restClient.get().uri(baseUrl + path).retrieve().body(MAP_TYPE);
            if (body == null) {
                return null;
            }
            Object measurements = body.get("measurements");
            if (measurements instanceof List<?> list && !list.isEmpty() && list.get(0) instanceof Map<?, ?> first) {
                Object value = first.get("value");
                return value instanceof Number number ? number.doubleValue() : null;
            }
            return null;
        } catch (RuntimeException e) {
            // 指标端点可能未开放，属于可选项，返回 null 不报错
            return null;
        }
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
}
