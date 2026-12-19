package com.ticket.trade.notification.infrastructure.config;

import com.ticket.trade.notification.application.support.NotificationOutboxRetentionSettings;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
@EnableConfigurationProperties(NotificationOutboxRetentionProperties.class)
public class NotificationOutboxRetentionConfig {

    @Bean
    public NotificationOutboxRetentionSettings notificationOutboxRetentionSettings(
            NotificationOutboxRetentionProperties properties) {
        return new NotificationOutboxRetentionSettings(properties.getSentDays());
    }
}
