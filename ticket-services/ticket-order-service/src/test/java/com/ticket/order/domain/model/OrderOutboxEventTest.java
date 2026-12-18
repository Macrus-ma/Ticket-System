package com.ticket.order.domain.model;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;

import static org.assertj.core.api.Assertions.assertThat;

class OrderOutboxEventTest {

    @Test
    @DisplayName("本地落单事件以待投递状态进入发件箱")
    void createsLocalPendingEvent() {
        LocalDateTime now = LocalDateTime.of(2026, 12, 19, 2, 30);

        OrderOutboxEvent event = OrderOutboxEvent.pendingLocal("ORDER-1", "EVENT-1", "{}", now);

        assertThat(event.status()).isEqualTo(OutboxStatus.LOCAL_PENDING);
        assertThat(event.nextRetryTime()).isEqualTo(now);
        assertThat(event.createTime()).isEqualTo(now);
    }

    @Test
    @DisplayName("发件箱状态编码可往返解析")
    void restoresStatusFromCode() {
        assertThat(OutboxStatus.of(OutboxStatus.LOCAL_PENDING.getCode()))
                .isEqualTo(OutboxStatus.LOCAL_PENDING);
    }
}
