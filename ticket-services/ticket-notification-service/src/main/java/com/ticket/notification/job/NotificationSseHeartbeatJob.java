package com.ticket.notification.job;

import com.ticket.notification.support.NotificationSseRegistry;
import lombok.RequiredArgsConstructor;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * SSE 心跳：定期发送注释帧，避免网关/反向代理因长时间无数据关闭连接。
 */
@Component
@RequiredArgsConstructor
public class NotificationSseHeartbeatJob {

    private final NotificationSseRegistry sseRegistry;

    @Scheduled(fixedDelayString = "${ticket.notification.sse.heartbeat-interval-ms:20000}")
    public void heartbeat() {
        sseRegistry.heartbeat();
    }
}
