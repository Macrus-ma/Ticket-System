package com.ticket.trade.service.impl.ticket;

import com.ticket.api.program.client.ProgramClient;
import com.ticket.api.program.dto.TicketCategoryDTO;
import com.ticket.api.ticket.event.OrderPaidEvent;
import com.ticket.api.ticket.event.OrderPaidTicket;
import com.ticket.common.core.api.RemoteResults;
import com.ticket.trade.config.ticket.TicketProperties;
import com.ticket.trade.dto.ticket.TicketReconcileResult;
import com.ticket.trade.entity.order.Order;
import com.ticket.trade.entity.order.OrderItem;
import com.ticket.trade.entity.order.OrderTicketUser;
import com.ticket.trade.entity.ticket.QuotaHolder;
import com.ticket.trade.entity.ticket.TicketRefund;
import com.ticket.trade.repository.ticket.QuotaRepository;
import com.ticket.trade.repository.ticket.TicketRefundRepository;
import com.ticket.trade.repository.ticket.TicketRepository;
import com.ticket.trade.service.order.OrderQueryService;
import com.ticket.trade.service.ticket.TicketOrderReconcileService;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * 已支付订单补票与出票超时检查（订单与票务合并后改为本地查询，兜底价值保留）：
 * <ul>
 *     <li>已支付但缺票的订单：幂等补票；</li>
 *     <li>走过准入但支付超过阈值仍未出票的订单：自动整单退款；</li>
 *     <li>管理端手动补票：忽略超时阈值，直接为区间内缺票订单补票。</li>
 * </ul>
 */
@Service
@RequiredArgsConstructor
public class TicketOrderReconcileServiceImpl implements TicketOrderReconcileService {

    private static final Logger log = LoggerFactory.getLogger(TicketOrderReconcileServiceImpl.class);

    private final OrderQueryService orderQueryService;
    private final ProgramClient programClient;
    private final TicketRepository ticketRepository;
    private final TicketRefundRepository ticketRefundRepository;
    private final QuotaRepository quotaRepository;
    private final TicketIssuanceService issuanceService;
    private final TicketIssueFailureRefundService issueFailureRefundService;
    private final TicketProperties properties;

    @Override
    public TicketReconcileResult reconcileRecent() {
        LocalDateTime from = LocalDateTime.now().minusHours(properties.getIssue().getReconcileLookbackHours());
        return reconcile(from, false);
    }

    @Override
    public TicketReconcileResult backfill(LocalDateTime fromPayTime) {
        LocalDateTime from = fromPayTime == null
                ? LocalDateTime.now().minusHours(properties.getIssue().getReconcileLookbackHours())
                : fromPayTime;
        return reconcile(from, true);
    }

    private TicketReconcileResult reconcile(LocalDateTime fromPayTime, boolean manual) {
        LocalDateTime now = LocalDateTime.now();
        int scanned = 0;
        int issued = 0;
        int refundRequested = 0;
        int skipped = 0;
        int failed = 0;
        LocalDateTime cursorPayTime = null;
        String cursorOrderNumber = null;
        int batchSize = Math.max(1, properties.getIssue().getReconcileBatchSize());
        while (true) {
            List<Order> page;
            try {
                page = orderQueryService.listPaidOrders(fromPayTime, cursorPayTime, cursorOrderNumber, batchSize);
            } catch (RuntimeException e) {
                log.warn("查询已支付订单失败，本轮补票跳过 fromPayTime={}", fromPayTime, e);
                break;
            }
            if (page == null || page.isEmpty()) {
                break;
            }
            for (Order order : page) {
                scanned++;
                try {
                    switch (reconcileOrder(order, now, manual)) {
                        case SKIPPED -> skipped++;
                        case REFUND_REQUESTED -> refundRequested++;
                        case ISSUED -> issued++;
                    }
                } catch (RuntimeException e) {
                    failed++;
                    log.warn("补票或出票超时补偿处理失败 orderNumber={} manual={}", order.getOrderNumber(), manual, e);
                }
            }
            if (page.size() < batchSize) {
                break;
            }
            Order last = page.getLast();
            if (last.getPayTime() == null || last.getOrderNumber() == null) {
                log.warn("已支付订单分页游标缺失，提前结束本轮补票");
                break;
            }
            cursorPayTime = last.getPayTime();
            cursorOrderNumber = last.getOrderNumber();
        }
        TicketReconcileResult result = new TicketReconcileResult(scanned, issued, refundRequested, skipped, failed);
        log.info("票务补票/出票超时检查完成 manual={} result={}", manual, result);
        return result;
    }

    /**
     * 处理单个已支付订单。返回结果只用于外层累计统计，异常仍交外层记为失败继续后续订单。
     */
    private ReconcileOutcome reconcileOrder(Order order, LocalDateTime now, boolean manual) {
        if (!ticketRepository.findByOrderNumber(order.getOrderNumber()).isEmpty()) {
            return ReconcileOutcome.SKIPPED;
        }
        TicketRefund autoRefund = ticketRefundRepository.findByOrderNumberAndType(
                order.getOrderNumber(), TicketRefund.TYPE_ISSUE_FAILURE).orElse(null);
        if (manual && autoRefund != null && autoRefund.getStatus() != TicketRefund.STATUS_FAILED) {
            // 自动退款处理中/已成功时不能补票，否则会出现“钱退了票还在”；失败后才允许人工补票补救
            return ReconcileOutcome.SKIPPED;
        }
        List<QuotaHolder> holders = quotaRepository.findByOrderNumber(order.getOrderNumber());
        if (!manual && !holders.isEmpty()) {
            return autoRefundIfTimedOut(order, now);
        }
        OrderPaidEvent event = buildBackfillEvent(order, now);
        if (event == null) {
            log.warn("已支付订单缺少补票所需字段，跳过 orderNumber={}", order.getOrderNumber());
            return ReconcileOutcome.SKIPPED;
        }
        issuanceService.issue(event);
        return ReconcileOutcome.ISSUED;
    }

    private ReconcileOutcome autoRefundIfTimedOut(Order order, LocalDateTime now) {
        if (order.getPayTime() == null
                || order.getPayTime().plusMinutes(properties.getIssue().getAutoRefundDelayMinutes()).isAfter(now)) {
            return ReconcileOutcome.SKIPPED;
        }
        TicketRefund refund = issueFailureRefundService.requestAutoRefund(order);
        if (refund.getStatus() == TicketRefund.STATUS_PROCESSING) {
            issueFailureRefundService.process(refund);
        }
        return ReconcileOutcome.REFUND_REQUESTED;
    }

    private OrderPaidEvent buildBackfillEvent(Order order, LocalDateTime now) {
        if (order.getItems() == null || order.getItems().isEmpty() || order.getTickets() == null
                || order.getTickets().isEmpty() || order.getShowTime() == null) {
            return null;
        }
        OrderItem item = order.getItems().getFirst();
        Long showTimeId = order.getShowTimeId();
        if (showTimeId == null) {
            showTimeId = resolveShowTimeId(order.getProgramId(), item.getCategoryId());
        }
        if (showTimeId == null) {
            return null;
        }
        List<OrderPaidTicket> buyers = order.getTickets().stream().
                filter(Objects::nonNull).
                map(this::toPaidTicket).
                toList();
        if (buyers.size() != item.getQuantity()) {
            return null;
        }
        return new OrderPaidEvent(UUID.randomUUID().toString(), order.getOrderNumber(), order.getUserId(),
                order.getProgramId(), order.getProgramTitle(), order.getVenueName(), showTimeId, order.getShowTime(),
                item.getCategoryId(), item.getCategoryName(), item.getPrice(), item.getQuantity(), order.getTotalAmount(),
                order.getPayTime() == null ? now : order.getPayTime(), buyers);
    }

    private OrderPaidTicket toPaidTicket(OrderTicketUser buyer) {
        return new OrderPaidTicket(buyer.getTicketUserId(), buyer.getName(), buyer.getIdNumber(),
                buyer.getSeatNo(), buyer.getSeatInfo());
    }

    private Long resolveShowTimeId(Long programId, Long categoryId) {
        try {
            List<TicketCategoryDTO> categories = RemoteResults.requireSuccess(programClient.listCategories(programId));
            if (categories == null) {
                return null;
            }
            return categories.stream().
                    filter(category -> Objects.equals(category.id(), categoryId)).
                    map(TicketCategoryDTO::showTimeId).
                    filter(Objects::nonNull).
                    findFirst().
                    orElse(null);
        } catch (RuntimeException e) {
            log.warn("补票解析场次失败 programId={} categoryId={}", programId, categoryId, e);
            return null;
        }
    }

    private enum ReconcileOutcome {
        SKIPPED,
        REFUND_REQUESTED,
        ISSUED
    }
}
