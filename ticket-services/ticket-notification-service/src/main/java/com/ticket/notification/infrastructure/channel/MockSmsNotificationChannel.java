package com.ticket.notification.infrastructure.channel;

import com.ticket.notification.domain.channel.DeliveryChannel;
import com.ticket.notification.domain.channel.NotificationChannel;
import com.ticket.notification.domain.channel.NotificationChannelMessage;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 演示用短信渠道。真实供应商接入前用日志模拟发送成功，投递任务仍按真实状态机推进。
 */
@Component
public class MockSmsNotificationChannel implements NotificationChannel {

    private static final Logger log = LoggerFactory.getLogger(MockSmsNotificationChannel.class);

    private final long simulatedLatencyMs;

    public MockSmsNotificationChannel(
            @Value("${ticket.notification.channels.mock-latency-ms:0}") long simulatedLatencyMs) {
        this.simulatedLatencyMs = Math.max(0L, simulatedLatencyMs);
    }

    @Override
    public DeliveryChannel channel() {
        return DeliveryChannel.SMS;
    }

    @Override
    public void send(NotificationChannelMessage message) {
        MockChannelLatency.await(simulatedLatencyMs);
        log.info("Mock 短信发送成功 deliveryId={} eventId={} recipient={} title={}",
                message.deliveryId(), message.eventId(), message.recipient(), message.title());
    }
}
