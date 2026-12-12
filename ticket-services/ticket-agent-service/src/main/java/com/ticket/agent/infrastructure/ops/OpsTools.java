package com.ticket.agent.infrastructure.ops;

import com.ticket.agent.domain.model.AiTrace;
import com.ticket.agent.domain.model.OperationLog;
import com.ticket.agent.domain.repository.AiTraceRepository;
import com.ticket.agent.domain.repository.OperationLogRepository;
import com.ticket.agent.domain.tool.ToolAuditRecorder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.cloud.client.ServiceInstance;
import org.springframework.cloud.client.discovery.DiscoveryClient;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;

/**
 * 运维助手工具。这里刻意不经过 MCP 客户端，直接注入 Eureka 发现与本地库查询，
 * 降低部署复杂度（agent 不依赖 mcp-server 也能提供运维问答）。
 * <p>
 * 运维工具同样要审计：它能看到全平台服务状态与日志，是最需要“谁在什么时候查了什么”的一类工具。
 * 但运维助手不绑定具体购票用户，因此审计里 userId/chatId 为空，由 ToolAuditRecorder 用 traceId 或 "system" 兜底标识调用方。
 * </p>
 */
@Component
public class OpsTools {

    private static final Logger log = LoggerFactory.getLogger(OpsTools.class);

    private static final DateTimeFormatter TIME_FORMATTER = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private final DiscoveryClient discoveryClient;

    private final OperationLogRepository operationLogRepository;

    private final AiTraceRepository aiTraceRepository;

    private final ToolAuditRecorder toolAuditRecorder;

    private final RestClient restClient = RestClient.create();

    public OpsTools(DiscoveryClient discoveryClient, OperationLogRepository operationLogRepository,
                    AiTraceRepository aiTraceRepository, ToolAuditRecorder toolAuditRecorder) {
        this.discoveryClient = discoveryClient;
        this.operationLogRepository = operationLogRepository;
        this.aiTraceRepository = aiTraceRepository;
        this.toolAuditRecorder = toolAuditRecorder;
    }

    @Tool(name = "getServiceList", description = "列出 Eureka 中注册的全部服务及其实例数量、IP 与端口")
    public String getServiceList() {
        return recordAudit("getServiceList", this::doGetServiceList);
    }

    @Tool(name = "getServiceHealth", description = "查询指定服务所有实例的 actuator 健康状态")
    public String getServiceHealth(
            @ToolParam(description = "服务名，例如 ticket-order-service") String serviceName) {
        return recordAudit("getServiceHealth", () -> doGetServiceHealth(serviceName));
    }

    @Tool(name = "getJvmMetrics", description = "查询指定服务的 JVM 内存使用指标（jvm.memory.used）")
    public String getJvmMetrics(
            @ToolParam(description = "服务名，例如 ticket-order-service") String serviceName) {
        return recordAudit("getJvmMetrics", () -> fetchMetric(serviceName, "jvm.memory.used", true));
    }

    @Tool(name = "queryOperationLogs", description = "查询业务操作日志，可按关键字、级别、traceId 过滤，最多返回 20 条")
    public String queryOperationLogs(
            @ToolParam(required = false, description = "消息关键字，模糊匹配") String keyword,
            @ToolParam(required = false, description = "日志级别，例如 ERROR、WARN、INFO") String level,
            @ToolParam(required = false, description = "链路 ID") String traceId,
            @ToolParam(required = false, description = "返回条数，默认 20，最大 50") Integer limit) {
        return recordAudit("queryOperationLogs", () -> doQueryOperationLogs(keyword, level, traceId, limit));
    }

    @Tool(name = "queryAiTraces", description = "查询最近的 AI 调用链路（模型、tokens、耗时、成功/失败），默认 10 条")
    public String queryAiTraces(
            @ToolParam(required = false, description = "返回条数，默认 10，最大 50") Integer limit) {
        return recordAudit("queryAiTraces", () -> doQueryAiTraces(limit));
    }

    /** 运维工具统一审计入口；这里不传 userId/chatId，由审计器用 traceId 标识调用方 */
    private String recordAudit(String toolName, Supplier<String> action) {
        long start = System.currentTimeMillis();
        try {
            String result = action.get();
            toolAuditRecorder.record(toolName, null, null, System.currentTimeMillis() - start, result, null);
            return result;
        } catch (RuntimeException e) {
            toolAuditRecorder.record(toolName, null, null, System.currentTimeMillis() - start, null, e);
            throw e;
        }
    }

    private String doGetServiceList() {
        try {
            List<String> services = discoveryClient.getServices();
            if (services == null || services.isEmpty()) {
                return "Eureka 中没有已注册的服务，可能是服务尚未启动或注册中心不可用。";
            }
            StringBuilder builder = new StringBuilder("已注册服务：\n");
            for (String service : services) {
                List<ServiceInstance> instances = discoveryClient.getInstances(service);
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
            // Eureka 客户端异常类型不可枚举；工具约定不向模型抛异常，翻译成中文提示降级返回
            log.warn("查询服务列表失败", e);
            return "查询服务列表失败：Eureka 暂时不可用，请稍后重试。";
        }
    }

    private String doGetServiceHealth(String serviceName) {
        List<ServiceInstance> instances = findInstances(serviceName);
        if (instances.isEmpty()) {
            return "未找到服务「" + serviceName + "」的可用实例，请先用 getServiceList 确认服务名。";
        }
        StringBuilder builder = new StringBuilder("服务 " + serviceName + " 健康状态：\n");
        for (ServiceInstance instance : instances) {
            String endpoint = instance.getUri() + "/actuator/health";
            try {
                String body = restClient.get().uri(endpoint).retrieve().body(String.class);
                builder.append("● ").append(instance.getHost()).append(":").append(instance.getPort())
                        .append(" → ").append(shorten(body, 300)).append("\n");
            } catch (RestClientException e) {
                // 单个实例健康检查失败不影响其他实例：就地降级为失败行，整体仍返回可用信息
                builder.append("● ").append(instance.getHost()).append(":").append(instance.getPort())
                        .append(" → 健康检查调用失败：").append(shorten(e.getMessage(), 120)).append("\n");
            }
        }
        return builder.toString().trim();
    }

    private String doQueryOperationLogs(String keyword, String level, String traceId, Integer limit) {
        int safeLimit = limit == null ? 20 : Math.max(1, Math.min(limit, 50));
        try {
            List<OperationLog> logs = operationLogRepository.search(keyword, level, traceId, safeLimit);
            if (logs.isEmpty()) {
                return "没有查询到符合条件的操作日志。";
            }
            StringBuilder builder = new StringBuilder("操作日志（" + logs.size() + " 条）：\n");
            for (OperationLog log : logs) {
                builder.append("● [").append(log.level()).append("] ")
                        .append(formatTime(log.createTime())).append(" ")
                        .append(log.serviceName() == null ? "" : log.serviceName()).append(" ")
                        .append("traceId=").append(log.traceId() == null ? "" : log.traceId()).append(" ")
                        .append(shorten(log.message(), 200)).append("\n");
            }
            return builder.toString().trim();
        } catch (DataAccessException e) {
            // 数据库不可用：工具约定不向模型抛异常，翻译成中文提示降级返回
            log.warn("查询操作日志失败", e);
            return "查询操作日志失败：数据库暂时不可用，请稍后重试。";
        }
    }

    private String doQueryAiTraces(Integer limit) {
        int safeLimit = limit == null ? 10 : Math.max(1, Math.min(limit, 50));
        try {
            List<AiTrace> traces = aiTraceRepository.listLatest(safeLimit);
            if (traces.isEmpty()) {
                return "暂无 AI 调用记录。";
            }
            StringBuilder builder = new StringBuilder("最近 AI 调用（" + traces.size() + " 条）：\n");
            for (AiTrace trace : traces) {
                builder.append("● ").append(formatTime(trace.createTime()))
                        .append(" model=").append(trace.model())
                        .append(" type=").append(trace.requestType())
                        .append(" tokens=").append(trace.totalTokens())
                        .append(" 耗时=").append(trace.latencyMs()).append("ms")
                        .append(" 结果=").append(trace.success() == 1 ? "成功" : "失败");
                if (trace.success() != 1 && trace.errorMessage() != null && !trace.errorMessage().isBlank()) {
                    builder.append(" 原因=").append(shorten(trace.errorMessage(), 120));
                }
                builder.append("\n");
            }
            return builder.toString().trim();
        } catch (DataAccessException e) {
            // 数据库不可用：工具约定不向模型抛异常，翻译成中文提示降级返回
            log.warn("查询 AI 调用链路失败", e);
            return "查询 AI 调用链路失败：数据库暂时不可用，请稍后重试。";
        }
    }

    private List<ServiceInstance> findInstances(String serviceName) {
        if (serviceName == null || serviceName.isBlank()) {
            return List.of();
        }
        try {
            return Optional.ofNullable(discoveryClient.getInstances(serviceName.trim())).orElse(List.of());
        } catch (RuntimeException e) {
            // 注册中心抖动时按「无实例」处理，由调用方给统一提示
            log.warn("获取服务实例失败 service={}", serviceName, e);
            return List.of();
        }
    }

    private String fetchMetric(String serviceName, String metricName, boolean bytesMetric) {
        List<ServiceInstance> instances = findInstances(serviceName);
        if (instances.isEmpty()) {
            return "未找到服务「" + serviceName + "」的可用实例，无法读取指标 " + metricName + "。";
        }
        ServiceInstance instance = instances.get(0);
        String endpoint = instance.getUri() + "/actuator/metrics/" + metricName;
        try {
            Map<String, Object> body = restClient.get().uri(endpoint).retrieve()
                    .body(new ParameterizedTypeReference<Map<String, Object>>() {
                    });
            // body 为空与 measurements 缺失同样视为「没有返回测量值」，一条判断表达完
            if (body == null || !(body.get("measurements") instanceof List<?> list) || list.isEmpty()) {
                return "指标 " + metricName + " 没有返回测量值。";
            }
            StringBuilder builder = new StringBuilder(serviceName + " 的 " + metricName + "：\n");
            for (Object item : list) {
                if (item instanceof Map<?, ?> measurement) {
                    Object statistic = measurement.get("statistic");
                    Object value = measurement.get("value");
                    builder.append("● ").append(statistic).append(" = ");
                    if (bytesMetric && value instanceof Number number) {
                        builder.append(String.format("%.2f", number.doubleValue() / 1024D / 1024D)).append(" MB");
                    } else {
                        builder.append(value);
                    }
                    builder.append("\n");
                }
            }
            return builder.toString().trim();
        } catch (RestClientException e) {
            // actuator 接口不可用：工具约定不向模型抛异常，返回带原因的中文提示
            log.warn("读取指标失败 service={} metric={}", serviceName, metricName, e);
            return "读取指标 " + metricName + " 失败：" + shorten(e.getMessage(), 150);
        }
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
