package com.ticket.notification.config;

import com.ticket.notification.support.NotificationRetentionSettings;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
@EnableConfigurationProperties(NotificationRetentionProperties.class)
public class NotificationRetentionConfig {

    @Bean
    public NotificationRetentionSettings notificationRetentionSettings(NotificationRetentionProperties properties) {
        return new NotificationRetentionSettings(
                properties.getReadNotificationDays(),
                properties.getDeliveryDays(),
                properties.getReplayedDeadLetterDays(),
                properties.getAuditDays());
    }
}
