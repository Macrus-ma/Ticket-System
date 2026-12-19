package com.ticket.notification.application;

import com.ticket.api.notification.event.TicketIssuedPayload;
import com.ticket.api.notification.event.TicketChangedPayload;
import com.ticket.api.notification.event.TicketAutoRefundedPayload;
import com.ticket.api.notification.event.TicketAutoRefundFailedPayload;
import com.ticket.api.notification.event.TicketRefundedPayload;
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

    public NotificationContent ticketRefunded(String orderNumber, TicketRefundedPayload payload) {
        String title = "退款成功";
        String summary = ticketSummary(payload.programTitle(), payload.showTime(), payload.categoryName());
        String content = ticketSubject(orderNumber, payload.ticketCode(), summary) +
                "已退款 " + amount(payload.refundAmount()) + " 元" +
                (payload.feeAmount() != null && payload.feeAmount().signum() > 0
                        ? "（手续费 " + amount(payload.feeAmount()) + " 元）" : "") +
                "，退款将原路退回。";
        return new NotificationContent(title, content, payload.refundNo());
    }

    public NotificationContent ticketChanged(String orderNumber, TicketChangedPayload payload) {
        String title = "改签成功";
        String content = ticketSubject(orderNumber, payload.ticketCode(), payload.programTitle()) +
                "已改签：" + showSlot(payload.fromShowTime(), payload.fromCategoryName()) +
                " → " + showSlot(payload.toShowTime(), payload.toCategoryName()) +
                seatChange(payload.fromSeatInfo(), payload.toSeatInfo()) + "。";
        return new NotificationContent(title, content, payload.changeNo());
    }

    public NotificationContent ticketAutoRefunded(String orderNumber, TicketAutoRefundedPayload payload) {
        String content = "订单 " + orderNumber + " 因出票失败已自动整单退款 " +
                amount(payload.refundAmount()) + " 元" +
                (isBlank(payload.reason()) ? "" : "（" + payload.reason() + "）") +
                "，退款将原路退回。";
        return new NotificationContent("自动退款成功", content, payload.refundNo());
    }

    public NotificationContent ticketAutoRefundFailed(String orderNumber, TicketAutoRefundFailedPayload payload) {
        String content = "订单 " + orderNumber + " 的出票失败自动退款未能完成，退款金额 " +
                amount(payload.refundAmount()) + " 元" +
                (isBlank(payload.failReason()) ? "" : "（" + payload.failReason() + "）") +
                "，请联系客服处理。";
        return new NotificationContent("自动退款失败", content, payload.refundNo());
    }

    private String ticketSummary(String programTitle, LocalDateTime showTime, String categoryName) {
        return (nullToEmpty(programTitle) + showTimeText(showTime) +
                (isBlank(categoryName) ? "" : " " + categoryName)).trim();
    }

    private String showSlot(LocalDateTime showTime, String categoryName) {
        return (showTimeText(showTime) + (isBlank(categoryName) ? "" : " " + categoryName)).trim();
    }

    private String ticketSubject(String orderNumber, String ticketCode, String detail) {
        return "订单 " + orderNumber + " 的电子票 " + ticketCode +
                (isBlank(detail) ? " " : "（" + detail + "）");
    }

    private String showTimeText(LocalDateTime showTime) {
        return showTime == null ? "" : " " + showTime.format(SHOW_TIME_FORMATTER);
    }

    private String seatChange(String fromSeatInfo, String toSeatInfo) {
        if (isBlank(fromSeatInfo) && isBlank(toSeatInfo)) {
            return "";
        }
        if (isBlank(fromSeatInfo)) {
            return "，新座位 " + toSeatInfo;
        }
        if (isBlank(toSeatInfo) || fromSeatInfo.equals(toSeatInfo)) {
            return "，座位 " + fromSeatInfo;
        }
        return "，座位 " + fromSeatInfo + " → " + toSeatInfo;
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
