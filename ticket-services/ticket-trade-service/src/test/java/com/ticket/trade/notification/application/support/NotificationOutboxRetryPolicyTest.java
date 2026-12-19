package com.ticket.trade.notification.application.support;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;

import static org.assertj.core.api.Assertions.assertThat;

class NotificationOutboxRetryPolicyTest {

    private final NotificationOutboxRetryPolicy policy = new NotificationOutboxRetryPolicy(2000, 30000);

    @Test
    @DisplayName("失败退避按 2s、4s、8s 指数增长并封顶 30s")
    void backsOffExponentially() {
        LocalDateTime now = LocalDateTime.of(2026, 12, 19, 12, 0);

        assertThat(policy.nextRetryAt(now, 1)).isEqualTo(now.plusSeconds(2));
        assertThat(policy.nextRetryAt(now, 2)).isEqualTo(now.plusSeconds(4));
        assertThat(policy.nextRetryAt(now, 3)).isEqualTo(now.plusSeconds(8));
        assertThat(policy.nextRetryAt(now, 6)).isEqualTo(now.plusSeconds(30));
        assertThat(policy.nextRetryAt(now, 100)).isEqualTo(now.plusSeconds(30));
    }
}
