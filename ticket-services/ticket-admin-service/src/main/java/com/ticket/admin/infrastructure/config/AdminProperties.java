package com.ticket.admin.infrastructure.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.ArrayList;
import java.util.List;

/**
 * 监控中心配置：检查周期、请求超时、业务指标、告警 webhook。
 */
@Getter
@Setter
@ConfigurationProperties(prefix = "ticket.admin")
public class AdminProperties {

    /** 定时巡检周期（毫秒） */
    private long checkIntervalMs = 60_000L;

    /** 拉取单个服务 actuator 的超时（毫秒），避免一个服务卡死拖慢整页 */
    private int requestTimeoutMs = 3_000;

    /** 健康检查路径 */
    private String healthPath = "/actuator/health";

    /** 指标路径模板，{metric} 会被替换成具体指标名 */
    private String metricsPath = "/actuator/metrics/{metric}";

    /** 健康状态下拉取的指标名 */
    private String memoryMetric = "jvm.memory.used";

    private String cpuMetric = "system.cpu.usage";

    /**
     * 业务指标名列表：巡检时逐个实例抓取 /actuator/metrics/{name}，把 measure 值写入历史。
     * <p>缺失（端点未暴露/指标尚未产生）的指标自动跳过，不影响实例健康判定。</p>
     */
    private List<String> businessMetrics = new ArrayList<>(List.of(
            "ticket.order.create",
            "ticket.stock.deduct",
            "ticket.order.reconcile.findings",
            "ticket.ai.chat"));

    /**
     * 实例连续多少轮巡检未出现在注册中心后，清理它的告警状态。
     * <p>太小会把 Eureka 短暂抖动当成实例下线，太大会让已下线实例长期占内存；默认 3 轮。</p>
     */
    private int alertAbsenceTolerance = 3;

    /** 告警总开关；关闭时只记录日志不发送 webhook */
    private boolean alertEnabled = true;

    /** 钉钉/企业微信机器人 webhook；为空则只打日志 */
    private String webhookUrl = "";
}
