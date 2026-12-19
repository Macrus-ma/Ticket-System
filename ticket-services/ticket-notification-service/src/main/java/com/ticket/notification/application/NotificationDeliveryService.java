package com.ticket.notification.application;

import com.ticket.api.notification.event.NotificationEvent;
import com.ticket.notification.domain.channel.DeliveryChannel;
import com.ticket.notification.domain.model.NotificationContent;
import com.ticket.notification.domain.model.NotificationDelivery;
import com.ticket.notification.domain.model.NotificationDeliveryStatus;
import com.ticket.notification.domain.model.NotificationPreference;
import com.ticket.notification.domain.repository.NotificationDeliveryRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;

/**
 * 站外投递任务创建：与站内信落库同一事务，按通道路由和用户偏好为每个事件生成邮件/短信任务。
 * 站内信始终必发，未配置任何站外渠道或用户关闭渠道时只是不创建对应投递任务。
 */
@Service
@RequiredArgsConstructor
public class NotificationDeliveryService {

    private final NotificationDeliveryRepository deliveries;
    private final NotificationChannelRouter router;
    private final NotificationRecipientResolver recipients;
    private final NotificationPreferenceService preferences;

    @Transactional(propagation = Propagation.MANDATORY)
    public void createForEvent(NotificationEvent event, NotificationContent content, Long notificationId,
                               LocalDateTime now) {
        NotificationPreference preference = preferences.get(event.userId());
        for (DeliveryChannel channel : router.channelsFor(event.type())) {
            if (!preference.allows(channel)) {
                continue;
            }
            deliveries.insert(new NotificationDelivery(
                    null,
                    notificationId,
                    event.eventId(),
                    event.userId(),
                    channel,
                    recipients.resolve(event.userId(), channel),
                    content.title(),
                    content.content(),
                    NotificationDeliveryStatus.PENDING,
                    0,
                    now,
                    null,
                    null,
                    now));
        }
    }
}
