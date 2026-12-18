package com.ticket.ticket.application;

import com.ticket.api.order.client.OrderClient;
import com.ticket.api.order.dto.OrderRefundLedgerCommand;
import com.ticket.api.pay.client.PayClient;
import com.ticket.api.pay.dto.RefundBillDTO;
import com.ticket.api.pay.dto.RefundCommand;
import com.ticket.api.program.client.ProgramClient;
import com.ticket.api.program.dto.TicketStockReleaseRequest;
import com.ticket.common.core.api.RemoteResults;
import com.ticket.common.core.api.ResultCode;
import com.ticket.common.core.exception.BusinessException;
import com.ticket.ticket.domain.model.Ticket;
import com.ticket.ticket.domain.model.TicketRefund;
import com.ticket.ticket.domain.repository.TicketRefundRepository;
import com.ticket.ticket.domain.repository.TicketRepository;
import com.ticket.ticket.domain.service.TicketRefundPolicy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/**
 * 按票退票编排：冻结票 → 支付服务按退款请求号部分退款 → 幂等释放库存与限购额度
 * → 写订单退款台账 → 标记票已退款。支付已成功但后续步骤失败时保持“退款中”，由重试任务幂等补完；
 * 只有支付服务明确返回失败才回滚冻结状态，避免已退款的钱与仍可入场的票同时存在。
 */
@Service
public class TicketRefundService {

    private static final Logger log = LoggerFactory.getLogger(TicketRefundService.class);

    private final TicketRepository tickets;
    private final TicketRefundRepository refunds;
    private final TicketRefundPersistenceService persistence;
    private final PayClient payClient;
    private final ProgramClient programClient;
    private final OrderClient orderClient;
    private final QuotaReservationService quotaReservationService;

    public TicketRefundService(TicketRepository tickets, TicketRefundRepository refunds,
                               TicketRefundPersistenceService persistence, PayClient payClient,
                               ProgramClient programClient, OrderClient orderClient,
                               QuotaReservationService quotaReservationService) {
        this.tickets = tickets;
        this.refunds = refunds;
        this.persistence = persistence;
        this.payClient = payClient;
        this.programClient = programClient;
        this.orderClient = orderClient;
        this.quotaReservationService = quotaReservationService;
    }

    /** 用户发起按票退票；同一张票退款处理中重复发起返回当前退款单 */
    public TicketRefund requestRefund(String ticketCode, Long userId) {
        Ticket ticket = tickets.findByTicketCode(ticketCode).
                orElseThrow(() -> new BusinessException(ResultCode.TICKET_NOT_FOUND));
        if (!ticket.userId().equals(userId)) {
            throw new BusinessException(ResultCode.FORBIDDEN, "无权退还他人的电子票");
        }
        if (ticket.status() == Ticket.STATUS_REFUNDING) {
            return refunds.findLatestByTicketIdAndType(ticket.id(), TicketRefund.TYPE_TICKET).
                    orElseThrow(() -> new BusinessException(ResultCode.TICKET_STATUS_INVALID, "退票处理中，请稍后查询"));
        }
        if (ticket.status() != Ticket.STATUS_VALID) {
            throw new BusinessException(ResultCode.TICKET_REFUND_NOT_ALLOWED,
                    ticket.status() == Ticket.STATUS_USED ? "已核销的电子票不能退票" : "当前电子票状态不支持退票");
        }
        LocalDateTime now = LocalDateTime.now();
        TicketRefundPolicy.RefundQuote quote = TicketRefundPolicy.quote(ticket, now);
        String refundNo = nextRefundNo(ticket);
        TicketRefund refund = new TicketRefund(null, refundNo, TicketRefund.TYPE_TICKET, ticket.id(),
                ticket.ticketCode(), ticket.orderNumber(), ticket.userId(), ticket.price(),
                quote.feeAmount(), quote.refundAmount(), quote.feeRate(), TicketRefund.STATUS_PROCESSING,
                "用户申请退票", "", 0, now, null, now);
        persistence.freezeAndCreate(ticket, refund);
        TicketRefund saved = refunds.findByRefundNo(refundNo).orElse(refund);
        process(saved);
        return refunds.findByRefundNo(refundNo).orElse(saved);
    }

    public TicketRefund getOwnedRefund(String refundNo, Long userId) {
        TicketRefund refund = refunds.findByRefundNo(refundNo).
                orElseThrow(() -> new BusinessException(ResultCode.NOT_FOUND, "退款申请不存在"));
        if (!refund.userId().equals(userId)) {
            throw new BusinessException(ResultCode.FORBIDDEN, "无权查看他人的退款申请");
        }
        return refund;
    }

    /** 退票前试算，供前端确认弹窗展示手续费与实退金额；只校验票状态与规则，不冻结票 */
    public TicketRefundPolicy.RefundQuote quoteRefund(String ticketCode, Long userId) {
        Ticket ticket = tickets.findByTicketCode(ticketCode).
                orElseThrow(() -> new BusinessException(ResultCode.TICKET_NOT_FOUND));
        if (!ticket.userId().equals(userId)) {
            throw new BusinessException(ResultCode.FORBIDDEN, "无权查看他人的电子票");
        }
        if (ticket.status() != Ticket.STATUS_VALID) {
            throw new BusinessException(ResultCode.TICKET_REFUND_NOT_ALLOWED,
                    ticket.status() == Ticket.STATUS_USED ? "已核销的电子票不能退票" : "当前电子票状态不支持退票");
        }
        return TicketRefundPolicy.quote(ticket, LocalDateTime.now());
    }

    /** 推进一笔按票退款任务；可由用户请求同步触发，也可由定时任务重试 */
    public void process(TicketRefund refund) {
        if (refund == null || refund.status() != TicketRefund.STATUS_PROCESSING
                || refund.refundType() != TicketRefund.TYPE_TICKET) {
            return;
        }
        LocalDateTime now = LocalDateTime.now();
        Ticket ticket = tickets.findByTicketCode(refund.ticketCode()).orElse(null);
        if (ticket == null) {
            refunds.markFailed(refund.id(), "电子票不存在，无法完成退票", now);
            log.error("按票退款失败：电子票不存在 refundNo={} ticketCode={}", refund.refundNo(), refund.ticketCode());
            return;
        }
        try {
            RefundBillDTO bill = RemoteResults.requireSuccess(payClient.getRefundByRequestNo(refund.refundNo()));
            if (bill == null) {
                bill = RemoteResults.requireSuccess(payClient.refund(new RefundCommand(
                        refund.orderNumber(), refund.refundAmount(), refund.reason(), refund.refundNo())));
            }
            if (bill == null) {
                throw new IllegalStateException("支付服务未返回退款单");
            }
            if (Integer.valueOf(RefundBillDTO.STATUS_FAILED).equals(bill.status())) {
                tickets.unfreezeRefund(ticket.id());
                refunds.markFailed(refund.id(), "支付渠道退款失败", now);
                log.warn("按票退款被支付渠道拒绝，已恢复电子票 refundNo={}", refund.refundNo());
                return;
            }
            if (!Integer.valueOf(RefundBillDTO.STATUS_SUCCESS).equals(bill.status())) {
                refunds.markRetry(refund.id(), refund.retryCount() == null ? 0 : refund.retryCount(),
                        now.plusSeconds(10), "支付退款处理中");
                return;
            }
            // 支付已成功：后续步骤都按确定性业务号幂等，失败由重试任务继续补完，绝不回退“退款中”
            RemoteResults.requireSuccess(programClient.releaseTicketStock(new TicketStockReleaseRequest(
                    ticket.programId(), ticket.categoryId(), ticket.showTimeId(), 1, ticket.orderNumber(),
                    "TREF-" + refund.refundNo(), seatList(ticket))));
            quotaReservationService.releaseConfirmed(ticket.orderNumber(), ticket.ticketUserId());
            RemoteResults.requireSuccess(orderClient.applyTicketRefund(new OrderRefundLedgerCommand(
                    ticket.orderNumber(), refund.refundNo(), ticket.id(), ticket.ticketCode(),
                    refund.refundAmount(), refund.feeAmount(), now)));
            if (!tickets.markRefunded(ticket.id(), now)) {
                throw new IllegalStateException("电子票标记已退款失败");
            }
            refunds.markSuccess(refund.id(), now);
            log.info("按票退款成功 refundNo={} ticketCode={}", refund.refundNo(), ticket.ticketCode());
        } catch (RuntimeException e) {
            int retries = (refund.retryCount() == null ? 0 : refund.retryCount()) + 1;
            long delaySeconds = Math.min(300L, 5L * Math.max(1, Math.min(retries, 60)));
            refunds.markRetry(refund.id(), retries, now.plusSeconds(delaySeconds), e.getMessage());
            log.warn("按票退款待重试 refundNo={} retry={} delay={}s", refund.refundNo(), retries, delaySeconds, e);
        }
    }

    private List<String> seatList(Ticket ticket) {
        return ticket.seatNo() == null || ticket.seatNo().isBlank() ? List.of() : List.of(ticket.seatNo());
    }

    /**
     * 退款请求号 = TR + 票码 + 随机段 + 订单号后 4 位分片基因。
     * 支付服务按 out_order_no 路由，末 4 位必须与订单分片基因一致。
     */
    private String nextRefundNo(Ticket ticket) {
        String orderNumber = ticket.orderNumber();
        String gene = orderNumber.length() <= 4 ? orderNumber : orderNumber.substring(orderNumber.length() - 4);
        String random = UUID.randomUUID().toString().replace("-", "").
                substring(0, 6).toUpperCase(Locale.ROOT);
        return "TR" + ticket.ticketCode() + "-" + random + "-" + gene;
    }
}
