package com.ticket.notification.application.support;

/**
 * 站外投递调度参数。批量、抢占、尝试次数与并发度集中为不可变配置，避免构造器参数膨胀。
 */
public record NotificationDeliverySettings(
        int batchSize,
        int claimSeconds,
        int maxAttempts,
        long baseBackoffMs,
        long maxBackoffMs,
        int concurrency
) {

    public NotificationDeliverySettings {
        batchSize = Math.max(1, batchSize);
        claimSeconds = Math.max(1, claimSeconds);
        maxAttempts = Math.max(1, maxAttempts);
        baseBackoffMs = Math.max(1L, baseBackoffMs);
        maxBackoffMs = Math.max(baseBackoffMs, maxBackoffMs);
        concurrency = Math.max(1, concurrency);
    }
}
