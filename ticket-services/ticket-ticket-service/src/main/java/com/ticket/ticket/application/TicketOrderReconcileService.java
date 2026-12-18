package com.ticket.ticket.application;

import com.ticket.api.order.client.OrderClient;
import com.ticket.api.order.dto.OrderDTO;
import com.ticket.api.order.dto.OrderItemDTO;
import com.ticket.api.order.dto.OrderTicketDTO;
import com.ticket.api.program.client.ProgramClient;
import com.ticket.api.program.dto.TicketCategoryDTO;
import com.ticket.api.ticket.event.OrderPaidEvent;
import com.ticket.api.ticket.event.OrderPaidTicket;
import com.ticket.common.core.api.RemoteResults;
import com.ticket.ticket.domain.model.QuotaHolder;
import com.ticket.ticket.domain.model.TicketRefund;
import com.ticket.ticket.domain.repository.QuotaRepository;
import com.ticket.ticket.domain.repository.TicketRefundRepository;
import com.ticket.ticket.domain.repository.TicketRepository;
import com.ticket.ticket.infrastructure.config.TicketProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * 已支付订单补票与出票超时检查：
 * <ul>
 *     <li>历史/事件丢失且没有准入记录（未走新下单流程）的已支付订单：幂等补票；</li>
 *     <li>走过准入但支付超过阈值仍未出票的订单：自动整单退款；</li>
 *     <li>管理端手动补票：忽略超时阈值，直接为区间内缺票订单补票。</li>
 * </ul>
 */
@Service
public class TicketOrderReconcileService {

    private static final Logger log = LoggerFactory.getLogger(TicketOrderReconcileService.class);

    private final OrderClient orderClient;
    private final ProgramClient programClient;
    private final TicketRepository tickets;
    private final TicketRefundRepository refunds;
    private final QuotaRepository quotaRepository;
    private final TicketIssuanceService issuanceService;
    private final TicketIssueFailureRefundService issueFailureRefundService;
    private final TicketProperties properties;

    public TicketOrderReconcileService(OrderClient orderClient, ProgramClient programClient,
                                       TicketRepository tickets, TicketRefundRepository refunds,
                                       QuotaRepository quotaRepository,
                                       TicketIssuanceService issuanceService,
                                       TicketIssueFailureRefundService issueFailureRefundService,
                                       TicketProperties properties) {
        this.orderClient = orderClient;
        this.programClient = programClient;
        this.tickets = tickets;
        this.refunds = refunds;
        this.quotaRepository = quotaRepository;
        this.issuanceService = issuanceService;
        this.issueFailureRefundService = issueFailureRefundService;
        this.properties = properties;
    }

    public TicketReconcileResult reconcileRecent() {
        LocalDateTime from = LocalDateTime.now().minusHours(properties.getIssue().getReconcileLookbackHours());
        return reconcile(from, false);
    }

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
            List<OrderDTO> page;
            try {
                page = RemoteResults.requireSuccess(orderClient.listPaidOrders(
                        fromPayTime.toString(),
                        cursorPayTime == null ? null : cursorPayTime.toString(),
                        cursorOrderNumber,
                        batchSize));
            } catch (RuntimeException e) {
                log.warn("查询已支付订单失败，本轮补票跳过 fromPayTime={}", fromPayTime, e);
                break;
            }
            if (page == null || page.isEmpty()) {
                break;
            }
            for (OrderDTO order : page) {
                scanned++;
                try {
                    if (!tickets.findByOrderNumber(order.orderNumber()).isEmpty()) {
                        skipped++;
                        continue;
                    }
                    java.util.Optional<TicketRefund> autoRefund = refunds.findByOrderNumberAndType(
                            order.orderNumber(), TicketRefund.TYPE_ISSUE_FAILURE);
                    if (manual && autoRefund.isPresent()
                            && autoRefund.get().status() != TicketRefund.STATUS_FAILED) {
                        // 自动退款处理中/已成功时不能补票，否则会出现“钱退了票还在”；失败后才允许人工补票补救
                        skipped++;
                        continue;
                    }
                    List<QuotaHolder> holders = quotaRepository.findByOrderNumber(order.orderNumber());
                    if (!manual && !holders.isEmpty()) {
                        boolean timeout = order.payTime() != null
                                && !order.payTime().plusMinutes(properties.getIssue().getAutoRefundDelayMinutes())
                                .isAfter(now);
                        if (timeout) {
                            TicketRefund refund = issueFailureRefundService.requestAutoRefund(order);
                            if (refund.status() == TicketRefund.STATUS_PROCESSING) {
                                issueFailureRefundService.process(refund);
                            }
                            refundRequested++;
                        } else {
                            skipped++;
                        }
                        continue;
                    }
                    OrderPaidEvent event = buildBackfillEvent(order, now);
                    if (event == null) {
                        skipped++;
                        log.warn("已支付订单缺少补票所需字段，跳过 orderNumber={}", order.orderNumber());
                        continue;
                    }
                    issuanceService.issue(event);
                    issued++;
                } catch (RuntimeException e) {
                    failed++;
                    log.warn("补票或出票超时补偿处理失败 orderNumber={} manual={}", order.orderNumber(), manual, e);
                }
            }
            if (page.size() < batchSize) {
                break;
            }
            OrderDTO last = page.getLast();
            if (last.payTime() == null || last.orderNumber() == null) {
                log.warn("已支付订单分页游标缺失，提前结束本轮补票");
                break;
            }
            cursorPayTime = last.payTime();
            cursorOrderNumber = last.orderNumber();
        }
        TicketReconcileResult result = new TicketReconcileResult(scanned, issued, refundRequested, skipped, failed);
        log.info("票务补票/出票超时检查完成 manual={} result={}", manual, result);
        return result;
    }

    private OrderPaidEvent buildBackfillEvent(OrderDTO order, LocalDateTime now) {
        if (order.items() == null || order.items().isEmpty() || order.tickets() == null
                || order.tickets().isEmpty() || order.showTime() == null) {
            return null;
        }
        OrderItemDTO item = order.items().getFirst();
        Long showTimeId = order.showTimeId();
        if (showTimeId == null) {
            showTimeId = resolveShowTimeId(order.programId(), item.categoryId());
        }
        if (showTimeId == null) {
            return null;
        }
        List<OrderPaidTicket> buyers = order.tickets().stream().
                filter(Objects::nonNull).
                map(this::toPaidTicket).
                toList();
        if (buyers.size() != item.quantity()) {
            return null;
        }
        return new OrderPaidEvent(UUID.randomUUID().toString(), order.orderNumber(), order.userId(),
                order.programId(), order.programTitle(), order.venueName(), showTimeId, order.showTime(),
                item.categoryId(), item.categoryName(), item.price(), item.quantity(), order.totalAmount(),
                order.payTime() == null ? now : order.payTime(), buyers);
    }

    private OrderPaidTicket toPaidTicket(OrderTicketDTO buyer) {
        return new OrderPaidTicket(buyer.ticketUserId(), buyer.name(), buyer.idNumber(), buyer.seatNo(),
                buyer.seatInfo());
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
}
