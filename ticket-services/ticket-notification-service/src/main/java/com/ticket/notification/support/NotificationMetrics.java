package com.ticket.notification.support;

import com.ticket.api.notification.event.NotificationEventType;
import com.ticket.notification.channel.DeliveryChannel;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * 通知中心业务指标。标签只放事件类型、渠道、结果等低基数字段，
 * 不放 eventId/userId，避免指标维度爆炸；通过 actuator metrics 观察消费与投递质量。
 */
@Component
@RequiredArgsConstructor
public class NotificationMetrics {

    private final MeterRegistry meterRegistry;

    public void consumed(NotificationEventType eventType) {
        consume(eventType, "success");
    }

    public void duplicate(NotificationEventType eventType) {
        consume(eventType, "duplicate");
    }

    public void consumeFailed(NotificationEventType eventType) {
        consume(eventType, "failed");
    }

    public void deadLetter(String reason) {
        meterRegistry.counter("ticket.notification.dead_letter", "reason", reason).increment();
    }

    public void delivery(DeliveryChannel channel, String outcome) {
        meterRegistry.counter("ticket.notification.delivery",
                "channel", channel.name(),
                "outcome", outcome).increment();
    }

    private void consume(NotificationEventType eventType, String outcome) {
        meterRegistry.counter("ticket.notification.consume",
                "event_type", eventType == null ? "UNKNOWN" : eventType.name(),
                "outcome", outcome).increment();
    }
}
