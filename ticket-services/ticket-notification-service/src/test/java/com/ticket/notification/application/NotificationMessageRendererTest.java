package com.ticket.notification.application;

import com.ticket.api.notification.event.TicketChangedPayload;
import com.ticket.api.notification.event.TicketAutoRefundedPayload;
import com.ticket.api.notification.event.TicketAutoRefundFailedPayload;
import com.ticket.api.notification.event.TicketIssuedPayload;
import com.ticket.api.notification.event.TicketRefundedPayload;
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

    @Test
    @DisplayName("退票成功文案包含票码、节目与退款金额，并说明手续费")
    void rendersTicketRefunded() {
        NotificationContent content = renderer.ticketRefunded("ORD-2", new TicketRefundedPayload(
                "TR-1",
                "TICKETCODE000001",
                "周末音乐会",
                LocalDateTime.of(2026, 12, 20, 19, 30),
                "VIP",
                new BigDecimal("200.00"),
                new BigDecimal("20.00"),
                new BigDecimal("180.00"),
                "用户申请退票",
                LocalDateTime.of(2026, 12, 19, 19, 0)));

        assertThat(content.title()).isEqualTo("退款成功");
        assertThat(content.content()).
                contains("订单 ORD-2 的电子票 TICKETCODE000001（周末音乐会 2026-12-20 19:30 VIP）").
                contains("已退款 180 元").
                contains("手续费 20 元").
                contains("原路退回");
        assertThat(content.bizNo()).isEqualTo("TR-1");
    }

    @Test
    @DisplayName("改签成功文案展示改签前后场次、票档与座位")
    void rendersTicketChanged() {
        NotificationContent content = renderer.ticketChanged("ORD-3", new TicketChangedPayload(
                "CHG-1",
                "TICKETCODE000002",
                "周末音乐会",
                "大剧院",
                LocalDateTime.of(2026, 12, 20, 19, 30),
                LocalDateTime.of(2026, 12, 21, 19, 30),
                "VIP",
                "VIP",
                "A-01",
                "B-02",
                LocalDateTime.of(2026, 12, 19, 19, 30)));

        assertThat(content.title()).isEqualTo("改签成功");
        assertThat(content.content()).
                contains("订单 ORD-3 的电子票 TICKETCODE000002（周末音乐会）").
                contains("2026-12-20 19:30 VIP → 2026-12-21 19:30 VIP").
                contains("座位 A-01 → B-02");
        assertThat(content.bizNo()).isEqualTo("CHG-1");
    }

    @Test
    @DisplayName("出票失败自动退款成功文案说明整单退款金额与原因")
    void rendersTicketAutoRefunded() {
        NotificationContent content = renderer.ticketAutoRefunded("ORD-4", new TicketAutoRefundedPayload(
                "AUTO-ORD-4", new BigDecimal("200.00"), "出票超时自动退款", LocalDateTime.of(2026, 12, 19, 20, 0)));

        assertThat(content.title()).isEqualTo("自动退款成功");
        assertThat(content.content()).
                contains("订单 ORD-4").
                contains("自动整单退款 200 元").
                contains("出票超时自动退款").
                contains("原路退回");
        assertThat(content.bizNo()).isEqualTo("AUTO-ORD-4");
    }

    @Test
    @DisplayName("出票失败自动退款最终失败文案提示金额、失败原因与人工处理")
    void rendersTicketAutoRefundFailed() {
        NotificationContent content = renderer.ticketAutoRefundFailed("ORD-5", new TicketAutoRefundFailedPayload(
                "AUTO-ORD-5", new BigDecimal("200.00"), "出票超时自动退款",
                "支付服务退款失败", LocalDateTime.of(2026, 12, 19, 20, 0)));

        assertThat(content.title()).isEqualTo("自动退款失败");
        assertThat(content.content()).
                contains("订单 ORD-5").
                contains("退款金额 200 元").
                contains("支付服务退款失败").
                contains("联系客服");
        assertThat(content.bizNo()).isEqualTo("AUTO-ORD-5");
    }
}
