package com.ticket.notification.application;

import com.ticket.api.notification.event.TicketIssuedPayload;
import com.ticket.notification.domain.model.NotificationContent;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;

/**
 * 把结构化事件渲染成站内信文案。模板集中在这里，消息体只传数据，便于以后换渠道或改文案。
 * 不依赖 Spring 容器也能单独测试。
 */
@Service
public class NotificationMessageRenderer {

    private static final DateTimeFormatter SHOW_TIME_FORMATTER = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

    public NotificationContent ticketIssued(String orderNumber, TicketIssuedPayload payload) {
        String title = "出票成功";
        String content = "订单 " + orderNumber + " 已支付并出票：" +
                nullToEmpty(payload.programTitle()) +
                (payload.showTime() == null ? "" : " " + payload.showTime().format(SHOW_TIME_FORMATTER)) +
                (isBlank(payload.categoryName()) ? "" : " " + payload.categoryName()) +
                " ×" + (payload.quantity() == null ? 0 : payload.quantity()) +
                "，共 " + amount(payload.totalAmount()) + " 元。可在票夹查看电子票。";
        return new NotificationContent(title, content, orderNumber);
    }

    private String amount(BigDecimal value) {
        return (value == null ? BigDecimal.ZERO : value).stripTrailingZeros().toPlainString();
    }

    private String nullToEmpty(String value) {
        return value == null ? "" : value;
    }

    private boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}
