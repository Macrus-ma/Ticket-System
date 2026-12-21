package com.ticket.notification.service.impl;

import com.ticket.api.notification.event.NotificationEvent;
import com.ticket.notification.channel.DeliveryChannel;
import com.ticket.notification.entity.NotificationContent;
import com.ticket.notification.entity.NotificationDelivery;
import com.ticket.notification.entity.NotificationPreference;
import com.ticket.notification.enums.NotificationDeliveryStatus;
import com.ticket.notification.repository.NotificationDeliveryRepository;
import com.ticket.notification.rule.NotificationPreferencePolicy;
import com.ticket.notification.service.NotificationPreferenceService;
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

    private final NotificationDeliveryRepository notificationDeliveryRepository;
    private final NotificationChannelRouter router;
    private final NotificationRecipientResolver recipients;
    private final NotificationPreferenceService notificationPreferenceService;

    @Transactional(propagation = Propagation.MANDATORY)
    public void createForEvent(NotificationEvent event, NotificationContent content, Long notificationId,
                               LocalDateTime now) {
        NotificationPreference preference = notificationPreferenceService.get(event.userId());
        for (DeliveryChannel channel : router.channelsFor(event.type())) {
            if (!NotificationPreferencePolicy.allows(preference, channel)) {
                continue;
            }
            notificationDeliveryRepository.save(NotificationDelivery.builder().
                    notificationId(notificationId).
                    eventId(event.eventId()).
                    userId(event.userId()).
                    channel(channel).
                    recipient(recipients.resolve(event.userId(), channel)).
                    title(content.title()).
                    content(content.content()).
                    status(NotificationDeliveryStatus.PENDING).
                    attempts(0).
                    nextRetryAt(now).
                    createTime(now).
                    build());
        }
    }
}
