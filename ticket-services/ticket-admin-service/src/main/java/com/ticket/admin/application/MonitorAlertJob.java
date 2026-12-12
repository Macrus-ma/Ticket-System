package com.ticket.admin.application;

import com.ticket.admin.infrastructure.config.AdminProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * 监控告警任务：周期巡检，由 {@link AlertStateMachine} 决定是否推送 webhook。
 * <p>
 * 日志与 webhook 都只在“状态发生变化”时输出：UP→非 UP 发 DOWN，非 UP→UP 发 RECOVERY，
 * 持续异常不重复推送，避免告警风暴。事件先由 {@code MonitorApplicationService.refresh()}
 * 写入 {@link AlertEventStore#record(List)}，这里取走 pending 并推送一次（一轮合并成一条消息）。
 * </p>
 * <p>
 * 本任务不抛异常：refresh() 内部已降级；webhook 推送失败只记录日志，等待下一轮事件。
 * </p>
 */
@Component
public class MonitorAlertJob {

    private static final Logger log = LoggerFactory.getLogger(MonitorAlertJob.class);

    private final MonitorApplicationService monitorApplicationService;

    private final AlertEventStore alertEventStore;

    private final AdminProperties properties;

    private final RestClient restClient;

    public MonitorAlertJob(MonitorApplicationService monitorApplicationService,
                           AlertEventStore alertEventStore,
                           AdminProperties properties,
                           RestClient restClient) {
        this.monitorApplicationService = monitorApplicationService;
        this.alertEventStore = alertEventStore;
        this.properties = properties;
        this.restClient = restClient;
    }

    @Scheduled(fixedDelayString = "${ticket.admin.check-interval-ms:60000}")
    public void check() {
        try {
            // 刷新内部会驱动状态机并把新事件写入 AlertEventStore
            monitorApplicationService.refresh();
        } catch (RuntimeException e) {
            // refresh() 自身已兜底，这里只防御调度线程上的意外，避免任务被静默取消
            log.error("监控巡检失败，本轮跳过告警推送", e);
            return;
        }

        List<AlertEvent> events = alertEventStore.drainPending();
        if (events.isEmpty()) {
            // 状态没有变化：不刷日志、不推 webhook
            return;
        }
        for (AlertEvent event : events) {
            if (event.type() == AlertEvent.Type.DOWN) {
                log.warn(event.message());
            } else {
                log.info(event.message());
            }
        }
        sendWebhook(buildContent(events));
    }

    private String buildContent(List<AlertEvent> events) {
        String details = events.stream()
                .map(event -> String.format("[%s] %s", event.type(), event.message()))
                .collect(Collectors.joining("\n"));
        return String.format("Ticket-System 监控告警：本轮 %d 条状态变化\n%s", events.size(), details);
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
