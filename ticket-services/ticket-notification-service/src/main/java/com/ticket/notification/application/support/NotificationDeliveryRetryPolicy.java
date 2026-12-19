package com.ticket.notification.application.support;

import java.time.Duration;
import java.time.LocalDateTime;

/**
 * 渠道投递退避：发送失败后指数增长并封顶，避免供应商抖动时立刻重试放大故障。
 */
public final class NotificationDeliveryRetryPolicy {

    private final long baseBackoffMs;

    private final long maxBackoffMs;

    public NotificationDeliveryRetryPolicy(long baseBackoffMs, long maxBackoffMs) {
        this.baseBackoffMs = Math.max(1L, baseBackoffMs);
        this.maxBackoffMs = Math.max(this.baseBackoffMs, maxBackoffMs);
    }

    /**
     * @param failedAttempts 本次失败后的累计失败次数，从 1 开始
     */
    public LocalDateTime nextRetryAt(LocalDateTime now, int failedAttempts) {
        int exponent = Math.min(Math.max(failedAttempts - 1, 0), 5);
        long delayMs = Math.min(baseBackoffMs << exponent, maxBackoffMs);
        return now.plus(Duration.ofMillis(delayMs));
    }
}
