package com.ticket.trade.notification.application.support;

import java.time.Duration;
import java.time.LocalDateTime;

/**
 * 通知发件箱投递退避：失败后指数增长并封顶，broker 恢复时不会瞬间打满。
 * 通知属于可延迟的外部副作用，因此不设判死，只由管理端观察长期积压。
 */
public final class NotificationOutboxRetryPolicy {

    private final long baseBackoffMs;

    private final long maxBackoffMs;

    public NotificationOutboxRetryPolicy(long baseBackoffMs, long maxBackoffMs) {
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
