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
import com.ticket.api.order.enums.OrderStatus;
import com.ticket.trade.mapper.order.OrderItemMapper;
import com.ticket.trade.mapper.order.OrderMapper;
import com.ticket.trade.mapper.ticket.TicketMapper;
import com.ticket.trade.repository.order.OrderRepository;
import com.ticket.trade.service.order.OrderQueryService;
import com.ticket.trade.service.ticket.TicketOrderReconcileService;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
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

    private final OrderRepository orderRepository;
    private final OrderMapper orderMapper;
    private final OrderItemMapper orderItemMapper;
    private final TicketMapper ticketMapper;
    private final ProgramClient programClient;
    private final TicketIssuanceService issuanceService;
    private final TicketIssueFailureRefundService issueFailureRefundService;
    private final TicketProperties properties;

    @Override
    public void issuePending() {
        int limit = OrderQueryService.paidPageSize(properties.getIssue().getReconcileBatchSize());
        List<String> due = orderMapper.findDueIssues(LocalDateTime.now(), limit);
        for (String number : due) {
            try {
                issuePendingOrder(number);
            } catch (RuntimeException e) {
                log.warn("出票任务失败，租约到期后重试 orderNumber={}", number, e);
            }
        }
    }

    private void issuePendingOrder(String number) {
        LocalDateTime now = LocalDateTime.now().truncatedTo(ChronoUnit.MILLIS);
        LocalDateTime lease = now.plusSeconds(15);
        if (!orderMapper.claimIssue(number, now, lease)) {
            return;
        }
        Order order = orderRepository.findByOrderNumber(number).orElseThrow();
        if (order.getStatus() != OrderStatus.PAID) {
            return;
        }
        if (timedOut(order, now) && requestTimeoutRefund(order)) {
            return;
        }
        issue(order, now, lease);
    }

    @Override
    public TicketReconcileResult reconcileRecent() {
        return reconcile(defaultStart(), false);
    }

    @Override
    public TicketReconcileResult backfill(LocalDateTime fromPayTime) {
        return reconcile(fromPayTime == null ? defaultStart() : fromPayTime, true);
    }

    private LocalDateTime defaultStart() {
        return LocalDateTime.now().minusHours(properties.getIssue().getReconcileLookbackHours());
    }

    private TicketReconcileResult reconcile(LocalDateTime fromPayTime, boolean manual) {
        LocalDateTime now = LocalDateTime.now();
        int scanned = 0;
        int issued = 0;
        int refundRequested = 0;
        int failed = 0;
        LocalDateTime cursorPayTime = null;
        String cursorOrderNumber = null;
        int batchSize = OrderQueryService.paidPageSize(properties.getIssue().getReconcileBatchSize());
        while (true) {
            List<Order> page = orderRepository.scanPaid(fromPayTime, cursorPayTime, cursorOrderNumber, batchSize);
            if (page.isEmpty()) {
                break;
            }
            scanned += page.size();
            List<String> numbers = page.stream().map(Order::getOrderNumber).toList();
            Map<String, Integer> expected = new HashMap<>();
            for (OrderItem item : orderItemMapper.quantities(numbers)) {
                expected.merge(item.getOrderNumber(), item.getQuantity(), Integer::sum);
            }
            Map<String, Integer> counts = new HashMap<>();
            for (String number : ticketMapper.issuedOrderNumbers(numbers)) {
                counts.merge(number, 1, Integer::sum);
            }

            List<String> missing = new ArrayList<>();
            for (String number : numbers) {
                int actual = counts.getOrDefault(number, 0);
                Integer quantity = expected.get(number);
                if (quantity == null || quantity < 1 || (actual > 0 && actual != quantity)) {
                    failed++;
                    log.error("出票数量异常，停止自动处理 orderNumber={} expected={} actual={}", number, quantity, actual);
                } else if (actual == 0) {
                    missing.add(number);
                }
            }
            if (!missing.isEmpty()) {
                for (Order order : orderRepository.loadPaidOrders(missing)) {
                    try {
                        if (!manual && timedOut(order, now) && requestTimeoutRefund(order)) {
                            refundRequested++;
                        } else if (manual || order.getIssueNextAttemptAt() == null) {
                            if (issue(order, now, order.getIssueNextAttemptAt())) {
                                issued++;
                            }
                        }
                    } catch (RuntimeException e) {
                        failed++;
                        log.warn("巡检订单失败 orderNumber={} manual={}", order.getOrderNumber(), manual, e);
                    }
                }
            }
            if (page.size() < batchSize) {
                break;
            }
            Order last = page.getLast();
            cursorPayTime = Objects.requireNonNull(last.getPayTime());
            cursorOrderNumber = Objects.requireNonNull(last.getOrderNumber());
        }
        int skipped = scanned - issued - refundRequested - failed;
        return new TicketReconcileResult(scanned, issued, refundRequested, skipped, failed);
    }

    private boolean timedOut(Order order, LocalDateTime now) {
        return order.getPayTime() != null
                && !order.getPayTime().plusMinutes(properties.getIssue().getAutoRefundDelayMinutes()).isAfter(now);
    }

    private boolean requestTimeoutRefund(Order order) {
        // 仅持久化退款决定。支付调用由退款任务在票务事务提交后执行。
        return issueFailureRefundService.requestAutoRefund(order).isPresent();
    }

    private boolean issue(Order order, LocalDateTime now, LocalDateTime lease) {
        OrderPaidEvent event = buildBackfillEvent(order, now);
        if (event == null) {
            throw new IllegalStateException("订单缺少出票快照");
        }
        if (!issuanceService.issue(event)) {
            return false;
        }
        if (lease != null && orderMapper.acknowledgeIssue(order.getOrderNumber(), lease) == 0) {
            log.info("出票已提交，认领状态变化，下一轮核对 orderNumber={}", order.getOrderNumber());
        }
        return true;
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
}
