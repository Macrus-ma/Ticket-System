package com.ticket.notification.application;

import com.ticket.api.notification.event.TicketIssuedPayload;
import com.ticket.notification.domain.model.NotificationContent;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDateTime;

import static org.assertj.core.api.Assertions.assertThat;

class NotificationMessageRendererTest {

    private final NotificationMessageRenderer renderer = new NotificationMessageRenderer();

    @Test
    @DisplayName("出票成功文案包含订单、节目、场次、票档、张数与金额")
    void rendersTicketIssued() {
        NotificationContent content = renderer.ticketIssued("ORD-1", new TicketIssuedPayload(
                1001L,
                "周末音乐会",
                "大剧院",
                LocalDateTime.of(2026, 12, 20, 19, 30),
                "VIP",
                2,
                new BigDecimal("200.00"),
                LocalDateTime.of(2026, 12, 19, 18, 0)));

        assertThat(content.title()).isEqualTo("出票成功");
        assertThat(content.content()).
                contains("订单 ORD-1").
                contains("周末音乐会").
                contains("2026-12-20 19:30").
                contains("VIP").
                contains("×2").
                contains("200 元").
                contains("票夹");
        assertThat(content.bizNo()).isEqualTo("ORD-1");
    }
}
