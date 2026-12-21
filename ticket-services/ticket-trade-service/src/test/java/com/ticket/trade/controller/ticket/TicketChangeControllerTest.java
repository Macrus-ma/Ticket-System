package com.ticket.trade.controller.ticket;

import com.ticket.api.pay.dto.PayBillDTO;
import com.ticket.api.ticket.dto.TicketChangeCommandDTO;
import com.ticket.common.core.api.PageResult;
import com.ticket.common.core.context.CurrentUser;
import com.ticket.common.core.context.UserContext;
import com.ticket.common.core.exception.UnauthorizedException;
import com.ticket.trade.dto.ticket.ChangeTicketRequest;
import com.ticket.trade.entity.ticket.Ticket;
import com.ticket.trade.entity.ticket.TicketChange;
import com.ticket.trade.entity.ticket.TicketRefund;
import com.ticket.trade.rule.ticket.TicketRefundPolicy;
import com.ticket.trade.service.ticket.PurchaseAdmissionService;
import com.ticket.trade.service.ticket.TicketChangePaymentService;
import com.ticket.trade.service.ticket.TicketChangeQueryService;
import com.ticket.trade.service.ticket.TicketChangeService;
import com.ticket.trade.service.ticket.TicketQrCodeService;
import com.ticket.trade.service.ticket.TicketQueryService;
import com.ticket.trade.service.ticket.TicketRefundService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

/** 分别从登录上下文和内部调用参数取用户，保证拆分后票夹和 Agent 的改签展示保持兼容。 */
class TicketChangeControllerTest {

    private final PurchaseAdmissionService admissions = mock(PurchaseAdmissionService.class);
    private final TicketQueryService tickets = mock(TicketQueryService.class);
    private final TicketQrCodeService codes = mock(TicketQrCodeService.class);
    private final TicketRefundService refunds = mock(TicketRefundService.class);
    private final TicketChangeService changes = mock(TicketChangeService.class);
    private final TicketChangePaymentService payments = mock(TicketChangePaymentService.class);
    private final TicketChangeQueryService queries = mock(TicketChangeQueryService.class);
    private final TicketController wallet = new TicketController(tickets, codes, refunds, changes, payments, queries);
    private final InternalTicketController agent =
            new InternalTicketController(admissions, tickets, refunds, changes, payments, queries);
    private final TicketChangeCommandDTO command = new TicketChangeCommandDTO(3L, 4L, List.of("B"), "MOCK");

    @BeforeEach
    void login() {
        UserContext.set(new CurrentUser(1L, "USER", "trace", "session"));
    }

    @AfterEach
    void cleanup() {
        UserContext.clear();
    }

    @Test
    void userRequiredBeforeReturningPrivateChange() {
        UserContext.clear();
        assertThatThrownBy(() -> wallet.changeDetail("C1")).isInstanceOf(UnauthorizedException.class);
        verifyNoInteractions(queries, payments);
    }

    @Test
    void sameOptionPriceAndDifferenceAreVisibleToBothCallers() {
        var option = new TicketChangeQueryService.ChangeOption(3L, LocalDateTime.now().plusDays(1),
                4L, "VIP", BigDecimal.TEN, BigDecimal.ONE);
        when(queries.listChangeOptions("T1", 1L)).thenReturn(List.of(option));
        when(queries.listChangeOptions("T2", 2L)).thenReturn(List.of(option));
        var view = wallet.changeOptions("T1").data().getFirst();
        var dto = agent.changeOptions("T2", 2L).data().getFirst();
        assertThat(view.priceDiff()).isEqualByComparingTo(BigDecimal.ONE);
        assertThat(dto.priceDiff()).isEqualByComparingTo(view.priceDiff());
        assertThat(dto.price()).isEqualByComparingTo(view.price());
        assertThat(dto.categoryId()).isEqualTo(4L);
        verifyNoInteractions(changes, payments);
    }

    @Test
    void pendingChangeExposesPaymentLinkWhenAvailableAndSurvivesPaymentOutage() {
        var pending = TicketChange.builder().changeNo("C1").status(TicketChange.STATUS_PENDING_PAY).
                priceDiff(BigDecimal.ONE).payBillNo("P1").build();
        var bill = new PayBillDTO(10L, "P1", "O1", 1L, BigDecimal.ONE, "MOCK", 1,
                null, null, LocalDateTime.now(), "mock://P1");
        when(changes.requestChange("T1", 1L, 3L, 4L, List.of("B"), "MOCK")).thenReturn(pending);
        when(queries.getOwnedChange("C1", 1L)).thenReturn(pending);
        when(payments.queryPayBill(pending)).thenReturn(bill, bill, null);

        var view = wallet.change("T1", new ChangeTicketRequest(3L, 4L, List.of("B"), "MOCK")).data();
        var dto = agent.change("T1", 1L, command).data();
        assertThat(view.payUrl()).isEqualTo("mock://P1");
        assertThat(dto.payUrl()).isEqualTo(view.payUrl());
        assertThat(dto.payStatus()).isEqualTo(view.payStatus());
        var detail = wallet.changeDetail("C1").data();
        assertThat(detail.payUrl()).isNull();
        assertThat(detail.statusDescription()).isEqualTo("待补款");
        assertThat(detail.priceDiff()).isEqualByComparingTo(BigDecimal.ONE);
    }

    @ParameterizedTest
    @CsvSource({
            "1,0,改签处理中,处理中,无需退款,无需退款",
            "2,1,改签成功,改签成功,退差处理中,处理中",
            "2,2,改签成功,改签成功,退差成功,退款成功",
            "3,3,改签失败/已取消,改签失败,退差失败,退款失败",
            "99,99,未知状态,未知状态,未知状态,未知状态",
            ",,未知状态,未知状态,'',未知状态"
    })
    void inactiveChangesDoNotQueryPayment(Integer status, Integer refundStatus, String userLabel, String agentLabel,
                                           String userRefundLabel, String agentRefundLabel) {
        var change = TicketChange.builder().status(status).refundStatus(refundStatus).build();
        when(queries.getOwnedChange("C1", 1L)).thenReturn(change);
        when(changes.requestChange("T2", 2L, 3L, 4L, List.of("B"), "MOCK")).thenReturn(change);
        var userView = wallet.changeDetail("C1").data();
        var agentView = agent.change("T2", 2L, command).data();
        assertThat(userView.statusDescription()).isEqualTo(userLabel);
        assertThat(agentView.statusDescription()).isEqualTo(agentLabel);
        assertThat(userView.refundStatusDescription()).isEqualTo(userRefundLabel);
        assertThat(agentView.refundStatusDescription()).isEqualTo(agentRefundLabel);
        verifyNoInteractions(payments);
    }

    @Test
    void changedTicketIsVisibleInWalletAndInternalDetails() {
        var ticket = Ticket.builder().ticketCode("T1").status(Ticket.STATUS_VALID).
                categoryName("VIP").price(BigDecimal.TEN).changeCount(1).build();
        when(tickets.listMine(1L, null, 1, 10)).thenReturn(PageResult.of(List.of(ticket), 1, 1, 10));
        when(tickets.getOwned("T1", 1L)).thenReturn(ticket);
        when(codes.content("T1")).thenReturn("entry");
        when(codes.pngBase64("entry")).thenReturn("image");
        assertThat(wallet.detail("T1").data().changeCount()).isOne();
        assertThat(agent.getOwnedTicket("T1", 1L).data().price()).isEqualByComparingTo(BigDecimal.TEN);
        assertThat(wallet.list(null, 1, 10).data().records().getFirst().categoryName()).isEqualTo("VIP");
        assertThat(agent.listTickets(1L, null, 1, 10).data().getFirst().categoryName()).isEqualTo("VIP");
        assertThat(wallet.qrcode("T1").data().imageBase64()).isEqualTo("image");
    }

    @Test
    void refundQuoteAndResultRemainDistinctFromChangeRefund() {
        var quote = new TicketRefundPolicy.RefundQuote(BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.TEN);
        var refund = TicketRefund.builder().ticketCode("T1").refundNo("R1").
                status(TicketRefund.STATUS_PROCESSING).refundAmount(BigDecimal.TEN).build();
        when(refunds.quoteRefund("T1", 1L)).thenReturn(quote);
        when(refunds.requestRefund("T1", 1L)).thenReturn(refund);
        when(refunds.getOwnedRefund("R1", 1L)).thenReturn(refund);
        assertThat(wallet.refundQuote("T1").data().refundAmount()).isEqualByComparingTo(BigDecimal.TEN);
        assertThat(agent.refundQuote("T1", 1L).data().refundAmount()).isEqualByComparingTo(BigDecimal.TEN);
        assertThat(wallet.refund("T1").data().statusDescription()).isEqualTo("退款处理中");
        assertThat(agent.refund("T1", 1L).data().statusDescription()).isEqualTo("处理中");
        refund.setStatus(TicketRefund.STATUS_SUCCESS);
        assertThat(wallet.refundDetail("R1").data().statusDescription()).isEqualTo("退款成功");
        verifyNoInteractions(changes, queries, payments);
    }
}
