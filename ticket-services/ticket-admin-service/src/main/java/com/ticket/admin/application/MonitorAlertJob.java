package com.ticket.admin.application;

import com.ticket.admin.infrastructure.config.AdminProperties;
import com.ticket.common.redis.lock.RedisLock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/** 刷新监控数据并投递共享队列中的告警。 */
@Component
public class MonitorAlertJob {

    private static final Logger log = LoggerFactory.getLogger(MonitorAlertJob.class);

    private final MonitorApplicationService monitorApplicationService;

    private final AlertEventStore alertEventStore;

    private final AdminProperties properties;

    private final RestClient restClient;

    private final RedisLock redisLock;

    public MonitorAlertJob(MonitorApplicationService monitorApplicationService,
                           AlertEventStore alertEventStore,
                           AdminProperties properties,
                           RestClient restClient, RedisLock redisLock) {
        this.monitorApplicationService = monitorApplicationService;
        this.alertEventStore = alertEventStore;
        this.properties = properties;
        this.restClient = restClient;
        this.redisLock = redisLock;
    }

    @Scheduled(fixedDelayString = "${ticket.admin.check-interval-ms:60000}")
    public void check() {
        monitorApplicationService.refresh();
        redisLock.runScheduled("ticket:monitor:alert-delivery", Duration.ofMinutes(1), Duration.ZERO,
                this::deliver);
    }

    private void deliver() {
        List<String> batch = alertEventStore.pending();
        if (batch.isEmpty()) {
            return;
        }
        if (sendWebhook(buildContent(alertEventStore.events(batch)))) {
            alertEventStore.acknowledge(batch);
        }
    }

    private String buildContent(List<AlertEvent> events) {
        String details = events.stream()
                .map(event -> String.format("[%s] %s", event.type(), event.message()))
                .collect(Collectors.joining("\n"));
        return String.format("Ticket-System 监控告警：本轮 %d 条状态变化\n%s", events.size(), details);
    }

    private boolean sendWebhook(String content) {
        String webhookUrl = properties.getWebhookUrl();
        if (!properties.isAlertEnabled() || webhookUrl == null || webhookUrl.isBlank()) {
            return true;
        }
        try {
            Map<String, Object> body = Map.of("msgtype", "text", "text", Map.of("content", content));
            var response = restClient.post().uri(webhookUrl).body(body).retrieve().
                    body(tools.jackson.databind.JsonNode.class);
            if (response != null && response.path("errcode").asInt(-1) == 0) {
                return true;
            }
            log.warn("告警 webhook 未确认接收，将在下一轮重试");
        } catch (RuntimeException e) {
            log.warn("告警 webhook 请求失败，将重试 exception={}", e.getClass().getSimpleName());
        }
        return false;
    }
}
