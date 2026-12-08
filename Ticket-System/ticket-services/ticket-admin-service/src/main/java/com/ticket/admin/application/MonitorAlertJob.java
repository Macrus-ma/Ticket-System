package com.ticket.admin.application;

import com.ticket.admin.infrastructure.config.AdminProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * 监控告警任务：周期巡检，发现不可用实例时记录日志并按配置推送 webhook。
 * <p>
 * 只在“从正常变为异常”时推送有意义，但当前实现按周期推送（简单直接）；
 * 生产可加状态去重，这里出于演示保留最小实现。
 * </p>
 */
@Component
public class MonitorAlertJob {

    private static final Logger log = LoggerFactory.getLogger(MonitorAlertJob.class);

    private static final ParameterizedTypeReference<Map<String, Object>> MAP_TYPE =
            new ParameterizedTypeReference<>() {
            };

    private final MonitorApplicationService monitorApplicationService;

    private final AdminProperties properties;

    private final RestClient restClient;

    public MonitorAlertJob(MonitorApplicationService monitorApplicationService,
                           AdminProperties properties,
                           RestClient restClient) {
        this.monitorApplicationService = monitorApplicationService;
        this.properties = properties;
        this.restClient = restClient;
    }

    @Scheduled(fixedDelayString = "${ticket.admin.check-interval-ms:60000}")
    public void check() {
        MonitorApplicationService.Summary summary;
        try {
            monitorApplicationService.refresh();
            summary = monitorApplicationService.snapshot(false);
        } catch (RuntimeException e) {
            log.error("监控巡检失败", e);
            return;
        }
        List<MonitorApplicationService.InstanceStatus> down = summary.downInstances();
        if (down.isEmpty()) {
            return;
        }
        String content = buildContent(summary, down);
        log.error(content);
        sendWebhook(content);
    }

    private String buildContent(MonitorApplicationService.Summary summary,
                                List<MonitorApplicationService.InstanceStatus> down) {
        String details = down.stream()
                .map(instance -> String.format("%s@%s:%d %s(%s)",
                        instance.serviceId(), instance.host(), instance.port(), instance.status(), instance.detail()))
                .collect(Collectors.joining("\n"));
        return String.format("Ticket-System 监控告警：%d 个实例不可用（服务 %d 个，实例 %d 个）\n%s",
                down.size(), summary.serviceCount(), summary.instanceCount(), details);
    }

    private void sendWebhook(String content) {
        if (!properties.isAlertEnabled()) {
            return;
        }
        String webhookUrl = properties.getWebhookUrl();
        if (webhookUrl == null || webhookUrl.isBlank()) {
            log.warn("未配置告警 webhook，仅记录日志");
            return;
        }
        try {
            // 钉钉/企业微信文本机器人通用格式
            Map<String, Object> body = Map.of("msgtype", "text", "text", Map.of("content", content));
            restClient.post().uri(webhookUrl).body(body).retrieve().toBodilessEntity();
        } catch (RuntimeException e) {
            log.error("告警 webhook 推送失败：{}", e.getMessage());
        }
    }
}
