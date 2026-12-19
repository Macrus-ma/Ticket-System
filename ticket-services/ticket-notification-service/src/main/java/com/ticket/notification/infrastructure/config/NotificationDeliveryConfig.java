package com.ticket.notification.infrastructure.config;

import com.ticket.notification.application.support.NotificationChannelResilienceSettings;
import com.ticket.notification.application.support.NotificationDeliverySettings;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Duration;

/**
 * 把可变配置转换成应用层不可变参数对象，避免应用服务直接依赖配置绑定类。
 */
@Configuration
@EnableConfigurationProperties(NotificationDeliveryProperties.class)
public class NotificationDeliveryConfig {

    @Bean
    public NotificationDeliverySettings notificationDeliverySettings(NotificationDeliveryProperties properties) {
        return new NotificationDeliverySettings(
                properties.getBatchSize(),
                properties.getClaimSeconds(),
                properties.getMaxAttempts(),
                properties.getBaseBackoffMs(),
                properties.getMaxBackoffMs(),
                properties.getConcurrency());
    }

    @Bean
    public NotificationChannelResilienceSettings notificationChannelResilienceSettings(
            NotificationDeliveryProperties properties) {
        NotificationDeliveryProperties.ResilienceProperties resilience = properties.getResilience();
        return new NotificationChannelResilienceSettings(
                Duration.ofMillis(resilience.getSendTimeoutMs()),
                resilience.getFailureRateThreshold(),
                resilience.getSlidingWindowSize(),
                resilience.getMinimumNumberOfCalls(),
                Duration.ofMillis(resilience.getWaitDurationInOpenStateMs()),
                resilience.getPermittedNumberOfCallsInHalfOpenState());
    }
}
