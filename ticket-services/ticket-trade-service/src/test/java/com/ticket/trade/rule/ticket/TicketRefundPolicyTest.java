package com.ticket.trade.rule.ticket;

import com.ticket.common.core.api.ResultCode;
import com.ticket.common.core.exception.BusinessException;
import com.ticket.trade.entity.ticket.Ticket;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDateTime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TicketRefundPolicyTest {

    private static final LocalDateTime SHOW_TIME = LocalDateTime.of(2026, 12, 30, 19, 30);

    @Test
    @DisplayName("距开演满 7 天不收手续费")
    void freeOfFeeAtSevenDaysOrEarlier() {
        TicketRefundPolicy.RefundQuote quote = TicketRefundPolicy.quote(
                ticket(), SHOW_TIME.minusDays(7));

        assertThat(quote.feeRate()).isEqualByComparingTo("0");
        assertThat(quote.feeAmount()).isEqualByComparingTo("0.00");
        assertThat(quote.refundAmount()).isEqualByComparingTo("100.00");
    }

    @Test
    @DisplayName("7 天内且满 48 小时收 10% 手续费，整 48 小时仍按 10%")
    void chargesTenPercentBetweenSevenDaysAndFortyEightHours() {
        TicketRefundPolicy.RefundQuote quote = TicketRefundPolicy.quote(
                ticket(), SHOW_TIME.minusHours(48));

        assertThat(quote.feeRate()).isEqualByComparingTo("0.1000");
        assertThat(quote.feeAmount()).isEqualByComparingTo("10.00");
        assertThat(quote.refundAmount()).isEqualByComparingTo("90.00");
    }

    @Test
    @DisplayName("不足 48 小时收 30% 手续费")
    void chargesThirtyPercentWithinFortyEightHours() {
        TicketRefundPolicy.RefundQuote quote = TicketRefundPolicy.quote(
                ticket(), SHOW_TIME.minusHours(47));

        assertThat(quote.feeRate()).isEqualByComparingTo("0.3000");
        assertThat(quote.feeAmount()).isEqualByComparingTo("30.00");
        assertThat(quote.refundAmount()).isEqualByComparingTo("70.00");
    }

    @Test
    @DisplayName("开演前 2 小时截止退票")
    void rejectsAtTwoHoursBeforeShow() {
        assertThatThrownBy(() -> TicketRefundPolicy.quote(ticket(), SHOW_TIME.minusHours(2))).
                isInstanceOf(BusinessException.class).
                satisfies(error -> assertThat(((BusinessException) error).getCode()).
                        isEqualTo(ResultCode.TICKET_REFUND_NOT_ALLOWED.getCode()));
        assertThatThrownBy(() -> TicketRefundPolicy.quote(ticket(), SHOW_TIME.minusHours(2).plusSeconds(1))).
                isInstanceOf(BusinessException.class);
    }

    private Ticket ticket() {
        Ticket ticket = Ticket.builder().
                ticketCode("ABCDEFGH23456789").
                orderNumber("202612180001").
                ticketUserId(2L).
                userId(3L).
                programId(4L).
                showTimeId(5L).
                categoryId(6L).
                categoryName("看台票").
                programTitle("测试演出").
                venueName("测试场馆").
                showTime(SHOW_TIME).
                seatInfo("").
                price(new BigDecimal("100.00")).
                holderName("张三").
                idType(1).
                idLast4("1234").
                status(Ticket.STATUS_VALID).
                changeCount(0).
                build();
        ticket.setId(1L);
        return ticket;
    }
}
