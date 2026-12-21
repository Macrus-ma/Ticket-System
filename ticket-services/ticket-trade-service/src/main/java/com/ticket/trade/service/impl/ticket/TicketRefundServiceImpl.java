package com.ticket.trade.service.impl.ticket;

import com.ticket.api.order.dto.OrderRefundLedgerCommand;
import com.ticket.api.pay.client.PayClient;
import com.ticket.api.pay.dto.RefundBillDTO;
import com.ticket.api.pay.dto.RefundCommand;
import com.ticket.api.program.client.ProgramClient;
import com.ticket.api.program.dto.TicketStockReleaseRequest;
import com.ticket.common.core.api.RemoteResults;
import com.ticket.common.core.api.ResultCode;
import com.ticket.common.core.exception.BusinessException;
import com.ticket.trade.entity.ticket.Ticket;
import com.ticket.trade.entity.ticket.TicketRefund;
import com.ticket.trade.repository.ticket.TicketRefundRepository;
import com.ticket.trade.repository.ticket.TicketRepository;
import com.ticket.trade.rule.ticket.TicketRefundPolicy;
import com.ticket.trade.service.order.OrderRefundService;
import com.ticket.trade.service.ticket.TicketRefundService;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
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
@RequiredArgsConstructor
public class TicketRefundServiceImpl implements TicketRefundService {

    private static final Logger log = LoggerFactory.getLogger(TicketRefundServiceImpl.class);

    private final TicketRepository ticketRepository;
    private final TicketRefundRepository ticketRefundRepository;
    private final TicketRefundPersistenceService ticketRefundPersistenceService;
    private final PayClient payClient;
    private final OrderRefundService orderRefundService;
    private final ProgramClient programClient;
    private final QuotaReservationService quotaReservationService;

    /** 用户发起按票退票；同一张票退款处理中重复发起返回当前退款单 */
    @Override
    public TicketRefund requestRefund(String ticketCode, Long userId) {
        Ticket ticket = ticketRepository.findByTicketCode(ticketCode).
                orElseThrow(() -> new BusinessException(ResultCode.TICKET_NOT_FOUND));
        if (!ticket.getUserId().equals(userId)) {
            throw new BusinessException(ResultCode.FORBIDDEN, "无权退还他人的电子票");
        }
        if (ticket.getStatus() == Ticket.STATUS_REFUNDING) {
            return ticketRefundRepository.findLatestByTicketIdAndType(ticket.getId(), TicketRefund.TYPE_TICKET).
                    orElseThrow(() -> new BusinessException(ResultCode.TICKET_STATUS_INVALID, "退票处理中，请稍后查询"));
        }
        if (ticket.getStatus() != Ticket.STATUS_VALID) {
            throw new BusinessException(ResultCode.TICKET_REFUND_NOT_ALLOWED,
                    ticket.getStatus() == Ticket.STATUS_USED ? "已核销的电子票不能退票" : "当前电子票状态不支持退票");
        }
        LocalDateTime now = LocalDateTime.now();
        TicketRefundPolicy.RefundQuote quote = TicketRefundPolicy.quote(ticket, now);
        String refundNo = nextRefundNo(ticket);
        TicketRefund refund = TicketRefund.builder().
                refundNo(refundNo).
                refundType(TicketRefund.TYPE_TICKET).
                ticketId(ticket.getId()).
                ticketCode(ticket.getTicketCode()).
                orderNumber(ticket.getOrderNumber()).
                userId(ticket.getUserId()).
                paidAmount(ticket.getPrice()).
                feeAmount(quote.feeAmount()).
                refundAmount(quote.refundAmount()).
                feeRate(quote.feeRate()).
                status(TicketRefund.STATUS_PROCESSING).
                reason("用户申请退票").
                build();
        ticketRefundPersistenceService.freezeAndCreate(ticket, refund);
        TicketRefund saved = ticketRefundRepository.findByRefundNo(refundNo).orElse(refund);
        process(saved);
        return ticketRefundRepository.findByRefundNo(refundNo).orElse(saved);
    }

    @Override
    public TicketRefund getOwnedRefund(String refundNo, Long userId) {
        TicketRefund refund = ticketRefundRepository.findByRefundNo(refundNo).
                orElseThrow(() -> new BusinessException(ResultCode.NOT_FOUND, "退款申请不存在"));
        if (!refund.getUserId().equals(userId)) {
            throw new BusinessException(ResultCode.FORBIDDEN, "无权查看他人的退款申请");
        }
        return refund;
    }

    /** 退票前试算，供前端确认弹窗展示手续费与实退金额；只校验票状态与规则，不冻结票 */
    @Override
    public TicketRefundPolicy.RefundQuote quoteRefund(String ticketCode, Long userId) {
        Ticket ticket = ticketRepository.findByTicketCode(ticketCode).
                orElseThrow(() -> new BusinessException(ResultCode.TICKET_NOT_FOUND));
        if (!ticket.getUserId().equals(userId)) {
            throw new BusinessException(ResultCode.FORBIDDEN, "无权查看他人的电子票");
        }
        if (ticket.getStatus() != Ticket.STATUS_VALID) {
            throw new BusinessException(ResultCode.TICKET_REFUND_NOT_ALLOWED,
                    ticket.getStatus() == Ticket.STATUS_USED ? "已核销的电子票不能退票" : "当前电子票状态不支持退票");
        }
        return TicketRefundPolicy.quote(ticket, LocalDateTime.now());
    }

    /** 推进一笔按票退款任务；可由用户请求同步触发，也可由定时任务重试 */
    @Override
    public void process(TicketRefund refund) {
        if (refund == null || refund.getStatus() != TicketRefund.STATUS_PROCESSING
                || refund.getRefundType() != TicketRefund.TYPE_TICKET) {
            return;
        }
        LocalDateTime now = LocalDateTime.now();
        Ticket ticket = ticketRepository.findByTicketCode(refund.getTicketCode()).orElse(null);
        if (ticket == null) {
            ticketRefundRepository.markFailed(refund.getId(), "电子票不存在，无法完成退票", now);
            log.error("按票退款失败：电子票不存在 refundNo={} ticketCode={}", refund.getRefundNo(), refund.getTicketCode());
            return;
        }
        try {
            RefundBillDTO bill = RemoteResults.requireSuccess(payClient.getRefundByRequestNo(refund.getRefundNo()));
            if (bill == null) {
                bill = RemoteResults.requireSuccess(payClient.refund(new RefundCommand(
                        refund.getOrderNumber(), refund.getRefundAmount(), refund.getReason(), refund.getRefundNo())));
            }
            if (bill == null) {
                throw new IllegalStateException("支付服务未返回退款单");
            }
            if (Integer.valueOf(RefundBillDTO.STATUS_FAILED).equals(bill.status())) {
                BigDecimal successAmount = bill.successAmount() == null ? java.math.BigDecimal.ZERO
                        : bill.successAmount();
                if (successAmount.signum() > 0) {
                    // 拆分退款已有部分子单成功：不能把票恢复为可入场，否则会出现“已退一部分钱仍可入场”
                    ticketRefundRepository.markFailed(refund.getId(), "支付渠道部分退款成功（" + successAmount.toPlainString()
                            + " 元）且存在失败子单，需人工处理", now);
                    log.error("按票拆分退款部分成功，已保留票冻结待人工处理 refundNo={} successAmount={}",
                            refund.getRefundNo(), successAmount);
                    return;
                }
                ticketRepository.unfreezeRefund(ticket.getId());
                String failReason = bill.failReason() == null || bill.failReason().isBlank()
                        ? "支付渠道退款失败" : bill.failReason();
                ticketRefundRepository.markFailed(refund.getId(), failReason, now);
                log.warn("按票退款被支付渠道拒绝，已恢复电子票 refundNo={} reason={}",
                        refund.getRefundNo(), failReason);
                return;
            }
            if (!Integer.valueOf(RefundBillDTO.STATUS_SUCCESS).equals(bill.status())) {
                ticketRefundRepository.markRetry(refund.getId(), refund.getRetryCount() == null ? 0 : refund.getRetryCount(),
                        now.plusSeconds(10), "支付退款处理中");
                return;
            }
            // 支付已成功：后续步骤都按确定性业务号幂等，失败由重试任务继续补完，绝不回退“退款中”
            RemoteResults.requireSuccess(programClient.releaseTicketStock(new TicketStockReleaseRequest(
                    ticket.getProgramId(), ticket.getCategoryId(), ticket.getShowTimeId(), 1, ticket.getOrderNumber(),
                    "TREF-" + refund.getRefundNo(), seatList(ticket))));
            quotaReservationService.releaseConfirmed(ticket.getOrderNumber(), ticket.getTicketUserId());
            orderRefundService.applyTicketRefund(new OrderRefundLedgerCommand(
                    ticket.getOrderNumber(), refund.getRefundNo(), ticket.getId(), ticket.getTicketCode(),
                    refund.getRefundAmount(), refund.getFeeAmount(), now));
            ticketRefundPersistenceService.complete(refund, ticket, now);
            log.info("按票退款成功 refundNo={} ticketCode={}", refund.getRefundNo(), ticket.getTicketCode());
        } catch (RuntimeException e) {
            int retries = (refund.getRetryCount() == null ? 0 : refund.getRetryCount()) + 1;
            long delaySeconds = Math.min(300L, 5L * Math.max(1, Math.min(retries, 60)));
            ticketRefundRepository.markRetry(refund.getId(), retries, now.plusSeconds(delaySeconds), e.getMessage());
            log.warn("按票退款待重试 refundNo={} retry={} delay={}s", refund.getRefundNo(), retries, delaySeconds, e);
        }
    }

    private List<String> seatList(Ticket ticket) {
        return ticket.getSeatNo() == null || ticket.getSeatNo().isBlank() ? List.of() : List.of(ticket.getSeatNo());
    }

    /**
     * 退款请求号 = TR + 票码 + 随机段 + 订单号后 4 位分片基因。
     * 支付服务按 out_order_no 路由，末 4 位必须与订单分片基因一致。
     */
    private String nextRefundNo(Ticket ticket) {
        String orderNumber = ticket.getOrderNumber();
        String gene = orderNumber.length() <= 4 ? orderNumber : orderNumber.substring(orderNumber.length() - 4);
        String random = UUID.randomUUID().toString().replace("-", "").
                substring(0, 6).toUpperCase(Locale.ROOT);
        return "TR" + ticket.getTicketCode() + "-" + random + "-" + gene;
    }
}
