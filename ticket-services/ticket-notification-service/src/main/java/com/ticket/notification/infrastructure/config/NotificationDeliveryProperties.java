package com.ticket.notification.infrastructure.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 站外投递调度与渠道韧性配置。本地 yml 与 Nacos 均使用 ticket.notification.delivery 前缀。
 */
@Getter
@Setter
@ConfigurationProperties(prefix = "ticket.notification.delivery")
public class NotificationDeliveryProperties {

    private int batchSize = 100;

    private int claimSeconds = 30;

    private int maxAttempts = 5;

    private long baseBackoffMs = 2000;

    private long maxBackoffMs = 30000;

    private int concurrency = 8;

    private ResilienceProperties resilience = new ResilienceProperties();

    @Getter
    @Setter
    public static class ResilienceProperties {

        private long sendTimeoutMs = 5000;

        private float failureRateThreshold = 50f;

        private int slidingWindowSize = 20;

        private int minimumNumberOfCalls = 10;

        private long waitDurationInOpenStateMs = 10000;

        private int permittedNumberOfCallsInHalfOpenState = 2;
    }
}
