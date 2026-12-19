package com.ticket.notification.application.support;

import java.time.Duration;

/**
 * 单次渠道调用的超时与按渠道熔断参数，由 Resilience4j 配置对象直接消费。
 */
public record NotificationChannelResilienceSettings(
        Duration sendTimeout,
        float failureRateThreshold,
        int slidingWindowSize,
        int minimumNumberOfCalls,
        Duration waitDurationInOpenState,
        int permittedNumberOfCallsInHalfOpenState
) {
}
