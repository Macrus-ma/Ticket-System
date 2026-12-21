package com.ticket.trade.rule.ticket;

import com.ticket.common.core.api.ResultCode;
import com.ticket.common.core.exception.BusinessException;
import com.ticket.trade.entity.ticket.Ticket;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;

/**
 * 按票退票规则（纯逻辑，不依赖 Spring）：开演前 2 小时截止；
 * 距开演 ≥7 天手续费 0%，48 小时（含）至 7 天 10%，不足 48 小时 30%。
 * 边界按“刚好 7 天/刚好 48 小时”保留更优档位，避免秒级误差引发争议。
 */
public final class TicketRefundPolicy {

    public static final BigDecimal RATE_7_DAYS = new BigDecimal("0.0000");
    public static final BigDecimal RATE_48_HOURS = new BigDecimal("0.1000");
    public static final BigDecimal RATE_LAST_48_HOURS = new BigDecimal("0.3000");

    private TicketRefundPolicy() {
    }

    public static RefundQuote quote(Ticket ticket, LocalDateTime now) {
        if (ticket.getPrice() == null || ticket.getPrice().signum() <= 0) {
            throw new BusinessException(ResultCode.TICKET_REFUND_NOT_ALLOWED, "电子票缺少有效票价，无法计算退款");
        }
        LocalDateTime showTime = ticket.getShowTime();
        if (showTime == null) {
            throw new BusinessException(ResultCode.TICKET_REFUND_NOT_ALLOWED, "电子票缺少开演时间，无法退票");
        }
        if (!now.isBefore(showTime.minusHours(2))) {
            throw new BusinessException(ResultCode.TICKET_REFUND_NOT_ALLOWED, "开演前 2 小时已截止退票");
        }
        BigDecimal rate;
        if (now.isAfter(showTime.minusHours(48))) {
            rate = RATE_LAST_48_HOURS;
        } else if (now.isAfter(showTime.minusDays(7))) {
            rate = RATE_48_HOURS;
        } else {
            rate = RATE_7_DAYS;
        }
        BigDecimal fee = ticket.getPrice().multiply(rate).setScale(2, RoundingMode.HALF_UP);
        BigDecimal refundAmount = ticket.getPrice().subtract(fee).setScale(2, RoundingMode.HALF_UP);
        return new RefundQuote(rate, fee, refundAmount);
    }

    public record RefundQuote(BigDecimal feeRate, BigDecimal feeAmount, BigDecimal refundAmount) {
    }
}
