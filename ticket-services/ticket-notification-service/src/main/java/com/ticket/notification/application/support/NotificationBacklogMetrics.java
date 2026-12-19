package com.ticket.notification.application.support;

import com.ticket.notification.domain.model.NotificationDeliveryStatus;
import com.ticket.notification.domain.repository.NotificationDeadLetterRepository;
import com.ticket.notification.domain.repository.NotificationDeliveryRepository;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.stereotype.Component;

/**
 * 通知积压指标：Gauge 在抓取时查询数据库，直接反映调度与运维需要关注的实时积压。
 */
@Component
public class NotificationBacklogMetrics {

    public NotificationBacklogMetrics(MeterRegistry registry,
                                      NotificationDeliveryRepository deliveries,
                                      NotificationDeadLetterRepository deadLetters) {
        Gauge.builder("ticket.notification.delivery.backlog", deliveries,
                        repository -> repository.countByStatus(NotificationDeliveryStatus.PENDING))
                .description("待投递站外通知任务数")
                .tag("status", NotificationDeliveryStatus.PENDING.name())
                .register(registry);
        Gauge.builder("ticket.notification.delivery.backlog", deliveries,
                        repository -> repository.countByStatus(NotificationDeliveryStatus.FAILED))
                .description("最终失败待人工处理的站外通知任务数")
                .tag("status", NotificationDeliveryStatus.FAILED.name())
                .register(registry);
        Gauge.builder("ticket.notification.dead_letter.backlog", deadLetters,
                        NotificationDeadLetterRepository::countPending)
                .description("待处理通知死信数")
                .tag("status", "PENDING")
                .register(registry);
    }
}
