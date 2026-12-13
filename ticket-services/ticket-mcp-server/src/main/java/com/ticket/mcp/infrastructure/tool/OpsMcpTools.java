package com.ticket.mcp.infrastructure.tool;

import com.ticket.mcp.infrastructure.persistence.mapper.OperationLogMapper;
import com.ticket.mcp.infrastructure.persistence.po.OperationLogPO;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.cloud.client.ServiceInstance;
import org.springframework.cloud.client.discovery.DiscoveryClient;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * MCP 服务暴露的运维工具：服务发现 + actuator 指标 + 操作日志。
 * 所有方法都返回中文文本；依赖不可用时返回可读原因，避免 MCP 客户端收到异常。
 */
@Component
public class OpsMcpTools {

    private static final Logger log = LoggerFactory.getLogger(OpsMcpTools.class);

    private static final DateTimeFormatter TIME_FORMATTER = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private static final Pattern STATUS_PATTERN = Pattern.compile("\"status\"\\s*:\\s*\"([^\"]+)\"");

    private static final int MAX_SERVICES = 20;

    private final DiscoveryClient discoveryClient;

    private final OperationLogMapper operationLogMapper;

    private final RestClient restClient;

    public OpsMcpTools(DiscoveryClient discoveryClient, OperationLogMapper operationLogMapper,
                       RestClient.Builder restClientBuilder) {
        this.discoveryClient = discoveryClient;
        this.operationLogMapper = operationLogMapper;
        // 用 Boot 自动配置的 Builder 构建，可被项目内的 RestClientCustomizer（超时等）统一接管
        this.restClient = restClientBuilder.build();
    }

    @Tool(name = "getServiceList", description = "列出 Eureka 中注册的全部服务、实例数量与 IP:端口")
    public String getServiceList() {
        try {
            List<String> services = discoveryClient.getServices();
            if (services.isEmpty()) {
                return "Eureka 中没有已注册的服务，可能是服务未启动或注册中心不可用。";
            }
            StringBuilder builder = new StringBuilder("已注册服务：\n");
            for (String service : services) {
                List<ServiceInstance> instances = findInstances(service);
                builder.append("● ").append(service).append("：").append(instances.size()).append(" 个实例");
                if (!instances.isEmpty()) {
                    builder.append("，");
                    for (int i = 0; i < instances.size(); i++) {
                        ServiceInstance instance = instances.get(i);
                        if (i > 0) {
                            builder.append("；");
                        }
                        builder.append(instance.getHost()).append(":").append(instance.getPort());
                    }
                }
                builder.append("\n");
            }
            return builder.toString().trim();
        } catch (RuntimeException e) {
            // 工具兜底：把依赖异常翻译成可读文本返回，避免 MCP 客户端收到原始异常
            log.warn("查询服务列表失败", e);
            return "查询服务列表失败：Eureka 暂时不可用，请稍后重试。";
        }
    }

    @Tool(name = "getServiceHealthOverview", description = "汇总各服务 actuator 健康状态；传 serviceName 时只看指定服务")
    public String getServiceHealthOverview(
            @ToolParam(required = false, description = "服务名，例如 ticket-order-service；不传则汇总全部服务") String serviceName) {
        List<String> services = resolveServiceNames(serviceName);
        if (services.isEmpty()) {
            return "未在 Eureka 中找到可查询的服务，请确认服务名或稍后重试。";
        }
        StringBuilder builder = new StringBuilder("服务健康总览：\n");
        for (String service : services) {
            List<ServiceInstance> instances = findInstances(service);
            if (instances.isEmpty()) {
                builder.append("● ").append(service).append("：未注册实例\n");
                continue;
            }
            for (ServiceInstance instance : instances) {
                String endpoint = instance.getUri() + "/actuator/health";
                try {
                    String body = restClient.get().uri(endpoint).retrieve().body(String.class);
                    builder.append("● ").append(service).append(" (").append(instance.getHost()).append(":").
                            append(instance.getPort()).append(") → ").append(extractStatus(body)).append("\n");
                } catch (RuntimeException e) {
                    // 单个实例的健康检查失败只影响一行结果，不中断其他实例的汇总
                    builder.append("● ").append(service).append(" (").append(instance.getHost()).append(":").
                            append(instance.getPort()).append(") → 健康检查失败：").
                            append(shorten(e.getMessage(), 120)).append("\n");
                }
            }
        }
        return builder.toString().trim();
    }

    @Tool(name = "getJvmMetrics", description = "查询 JVM 内存使用指标（jvm.memory.used），不传服务名则汇总全部服务")
    public String getJvmMetrics(
            @ToolParam(required = false, description = "服务名；不传则汇总全部服务") String serviceName) {
        return collectMetric(serviceName, "jvm.memory.used", true);
    }

    @Tool(name = "getGcMetrics", description = "查询 JVM GC 指标（jvm.gc.pause），不传服务名则汇总全部服务")
    public String getGcMetrics(
            @ToolParam(required = false, description = "服务名；不传则汇总全部服务") String serviceName) {
        return collectMetric(serviceName, "jvm.gc.pause", false);
    }

    @Tool(name = "getThreadMetrics", description = "查询 JVM 线程指标（jvm.threads.live），不传服务名则汇总全部服务")
    public String getThreadMetrics(
            @ToolParam(required = false, description = "服务名；不传则汇总全部服务") String serviceName) {
        return collectMetric(serviceName, "jvm.threads.live", false);
    }

    @Tool(name = "getCpuMetrics", description = "查询系统 CPU 使用率（system.cpu.usage），不传服务名则汇总全部服务")
    public String getCpuMetrics(
            @ToolParam(required = false, description = "服务名；不传则汇总全部服务") String serviceName) {
        return collectMetric(serviceName, "system.cpu.usage", false);
    }

    @Tool(name = "searchLogs", description = "检索业务操作日志，支持关键字（message 模糊）、级别、traceId 过滤，默认返回 20 条")
    public String searchLogs(
            @ToolParam(required = false, description = "消息关键字，模糊匹配") String keyword,
            @ToolParam(required = false, description = "日志级别：ERROR/WARN/INFO/DEBUG") String level,
            @ToolParam(required = false, description = "链路 ID") String traceId,
            @ToolParam(required = false, description = "返回条数，默认 20，最大 50") Integer limit) {
        return doSearchLogs(keyword, level, traceId, limit);
    }

    @Tool(name = "searchLogsByTraceId", description = "按 traceId 精确检索一次请求链路涉及的全部操作日志")
    public String searchLogsByTraceId(
            @ToolParam(description = "链路 ID，飞书/网关响应头 X-Trace-Id") String traceId,
            @ToolParam(required = false, description = "返回条数，默认 20，最大 50") Integer limit) {
        if (traceId == null || traceId.isBlank()) {
            return "查询失败：traceId 不能为空。";
        }
        return doSearchLogs(null, null, traceId, limit);
    }

    private String doSearchLogs(String keyword, String level, String traceId, Integer limit) {
        int safeLimit = limit == null ? 20 : Math.max(1, Math.min(limit, 50));
        try {
            List<OperationLogPO> logs = operationLogMapper.searchLogs(trimToNull(keyword), trimToNull(level),
                    trimToNull(traceId), safeLimit);
            if (logs.isEmpty()) {
                return "没有查询到符合条件的操作日志。";
            }
            StringBuilder builder = new StringBuilder("操作日志（" + logs.size() + " 条）：\n");
            for (OperationLogPO log : logs) {
                builder.append("● [").append(log.getLevel()).append("] ").
                        append(formatTime(log.getCreateTime())).append(" ").
                        append(log.getServiceName() == null ? "" : log.getServiceName()).append(" ").
                        append("traceId=").append(log.getTraceId() == null ? "" : log.getTraceId()).append(" ").
                        append(shorten(log.getMessage(), 200)).append("\n");
            }
            return builder.toString().trim();
        } catch (RuntimeException e) {
            // 工具兜底：数据库不可用时返回可读原因，而不是把异常抛给 MCP 客户端
            log.warn("查询操作日志失败", e);
            return "查询操作日志失败：数据库暂时不可用，请稍后重试。";
        }
    }

    private String collectMetric(String serviceName, String metricName, boolean bytesMetric) {
        List<String> services = resolveServiceNames(serviceName);
        if (services.isEmpty()) {
            return "未在 Eureka 中找到可查询的服务，无法读取指标 " + metricName + "。";
        }
        StringBuilder builder = new StringBuilder();
        for (String service : services.stream().limit(MAX_SERVICES).toList()) {
            List<ServiceInstance> instances = findInstances(service);
            if (instances.isEmpty()) {
                builder.append("● ").append(service).append("：未注册实例\n");
                continue;
            }
            ServiceInstance instance = instances.get(0);
            String endpoint = instance.getUri() + "/actuator/metrics/" + metricName;
            try {
                Map<String, Object> body = restClient.get().uri(endpoint).retrieve().
                        body(new ParameterizedTypeReference<Map<String, Object>>() {
                        });
                Object measurements = body == null ? null : body.get("measurements");
                if (!(measurements instanceof List<?> list) || list.isEmpty()) {
                    builder.append("● ").append(service).append("：指标无测量值\n");
                    continue;
                }
                builder.append("● ").append(service).append("（").append(metricName).append("）：");
                for (int i = 0; i < list.size(); i++) {
                    if (list.get(i) instanceof Map<?, ?> measurement) {
                        if (i > 0) {
                            builder.append("，");
                        }
                        builder.append(measurement.get("statistic")).append("=");
                        Object value = measurement.get("value");
                        if (bytesMetric && value instanceof Number number) {
                            builder.append(String.format("%.2f", number.doubleValue() / 1024D / 1024D)).append("MB");
                        } else {
                            builder.append(value);
                        }
                    }
                }
                builder.append("\n");
            } catch (RuntimeException e) {
                // 单个实例读取指标失败只影响一行结果，不中断其他实例的汇总
                builder.append("● ").append(service).append("：读取指标失败：").
                        append(shorten(e.getMessage(), 120)).append("\n");
            }
        }
        return builder.toString().trim();
    }

    private List<String> resolveServiceNames(String serviceName) {
        try {
            if (serviceName != null && !serviceName.isBlank()) {
                return List.of(serviceName.trim());
            }
            return discoveryClient.getServices();
        } catch (RuntimeException e) {
            // 注册中心不可用时降级为空列表，由各工具统一返回“未找到服务”的可读提示
            log.warn("获取服务列表失败", e);
            return List.of();
        }
    }

    private List<ServiceInstance> findInstances(String serviceName) {
        try {
            return discoveryClient.getInstances(serviceName);
        } catch (RuntimeException e) {
            // 单服务实例查询失败降级为空列表，避免影响整份汇总结果
            log.warn("获取服务实例失败 service={}", serviceName, e);
            return List.of();
        }
    }

    private String extractStatus(String body) {
        if (body == null || body.isBlank()) {
            return "无响应";
        }
        Matcher matcher = STATUS_PATTERN.matcher(body);
        return matcher.find() ? matcher.group(1) : shorten(body, 100);
    }

    private String trimToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    private String formatTime(LocalDateTime time) {
        return time == null ? "-" : time.format(TIME_FORMATTER);
    }

    private String shorten(String text, int maxLength) {
        if (text == null) {
            return "";
        }
        String singleLine = text.replaceAll("\\s+", " ").trim();
        return singleLine.length() <= maxLength ? singleLine : singleLine.substring(0, maxLength) + "...";
    }
}
