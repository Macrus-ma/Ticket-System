package com.ticket.order.application;

import com.ticket.api.order.dto.OrderCreateCommand;
import com.ticket.api.order.dto.OrderPaidCommand;
import com.ticket.api.order.enums.OrderStatus;
import com.ticket.api.pay.client.PayClient;
import com.ticket.api.pay.dto.PayBillDTO;
import com.ticket.api.pay.dto.PayCreateCommand;
import com.ticket.api.program.enums.SeatMode;
import com.ticket.api.ticket.event.OrderPaidEvent;
import com.ticket.api.ticket.event.OrderPaidTicket;
import com.ticket.common.core.api.RemoteResults;
import com.ticket.common.core.api.ResultCode;
import com.ticket.common.core.context.UserContext;
import com.ticket.common.core.exception.BusinessException;
import com.ticket.order.domain.model.Order;
import com.ticket.order.domain.model.OrderItem;
import com.ticket.order.domain.repository.OrderRepository;
import com.ticket.order.infrastructure.metrics.OrderMetrics;
import com.ticket.ticket.application.TicketIssuanceService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;

/** 订单写入入口，负责请求校验、业务指标与持久化订单的状态流转。 */
@Service
@RequiredArgsConstructor
public class OrderServiceImpl implements OrderService {

    private static final String ORDER_STATE_CHANGED = "订单状态已变化";

    private final OrderCreationService creation;
    private final OrderRepository orderRepository;
    private final OrderPersistenceService persistence;
    private final PayClient payClient;
    private final OrderMetrics orderMetrics;
    private final TicketIssuanceService ticketIssuanceService;

    @Override
    public Order create(OrderCreateCommand command) {
        return create(command, OrderAdmissionContext.empty());
    }

    @Override
    public Order create(OrderCreateCommand command, OrderAdmissionContext context) {
        try {
            Order order = creation.create(normalize(command),
                    context == null ? OrderAdmissionContext.empty() : context);
            orderMetrics.countCreate(order.getFailureCode() == null
                    ? OrderMetrics.RESULT_SUCCESS : createResult(order.getFailureCode()));
            return order;
        } catch (BusinessException e) {
            orderMetrics.countCreate(createResult(e.getCode()));
            throw e;
        } catch (RuntimeException e) {
            orderMetrics.countCreate(OrderMetrics.RESULT_ERROR);
            throw e;
        }
    }

    @Override
    public void cancel(String orderNumber) {
        Order order = requireOwnedOrder(orderNumber);
        LocalDateTime now = LocalDateTime.now();
        order.cancel(now);
        if (!persistence.cancel(order, now, false)) {
            throw new BusinessException(ResultCode.ORDER_STATUS_INVALID, ORDER_STATE_CHANGED + "，请刷新后重试");
        }
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void markPaid(String orderNumber, OrderPaidCommand command) {
        if (!orderNumber.equals(command.orderNumber())) {
            throw new BusinessException(ResultCode.CONFLICT, "支付通知订单号不一致");
        }
        Order order = requireOrder(orderNumber);
        if (order.getTotalAmount().compareTo(command.payAmount()) != 0) {
            throw new BusinessException(ResultCode.CONFLICT, "实付金额与订单金额不一致");
        }
        if (order.isPaid() || order.isRefunded()
                || order.getStatus() == OrderStatus.PARTIALLY_REFUNDED) {
            return;
        }
        order.pay(command.payTime());
        if (persistence.markPaid(order, command.payTime())) {
            // 订单已支付与出票在同一本地事务：出票失败会回滚订单状态，由支付通知重试继续推进
            ticketIssuanceService.issue(paidEvent(order, command.payTime()));
            return;
        }
        Order latest = requireOrder(orderNumber);
        if (!latest.isPaid() && !latest.isRefunded()) {
            throw new BusinessException(ResultCode.ORDER_STATUS_INVALID, ORDER_STATE_CHANGED);
        }
    }

    @Override
    public void markRefunded(String orderNumber) {
        Order order = requireOrder(orderNumber);
        if (order.isRefunded() || order.getStatus() == OrderStatus.CANCEL) {
            return;
        }
        order.refund();
        if (!persistence.markRefunded(order) && !requireOrder(orderNumber).isRefunded()) {
            throw new BusinessException(ResultCode.ORDER_STATUS_INVALID, ORDER_STATE_CHANGED + "，无法退款");
        }
    }

    /** 创建支付单（支付服务按 orderNumber 幂等，重复调用返回同一张支付单） */
    @Override
    public PayBillDTO createPayment(String orderNumber) {
        Order order = requireOwnedOrder(orderNumber);
        if (!OrderStatus.canStartPayment(order.getStatus().getCode(), order.getExpireAt(), LocalDateTime.now())) {
            throw new BusinessException(ResultCode.ORDER_STATUS_INVALID, "只有未过期的待支付订单可以发起支付");
        }
        String subject = order.getProgramTitle() == null || order.getProgramTitle().isBlank()
                ? "票务订单" : order.getProgramTitle();
        PayCreateCommand payment = new PayCreateCommand(orderNumber, order.getUserId(), order.getTotalAmount(), subject);
        return Objects.requireNonNull(RemoteResults.requireSuccess(payClient.createPayment(payment)),
                "支付服务成功响应缺少支付单数据");
    }

    private Order requireOwnedOrder(String orderNumber) {
        Long userId = UserContext.requireUserId();
        Order order = requireOrder(orderNumber);
        if (!order.getUserId().equals(userId)) {
            throw new BusinessException(ResultCode.FORBIDDEN, "无权操作他人的订单");
        }
        return order;
    }

    private Order requireOrder(String orderNumber) {
        return orderRepository.findByOrderNumber(orderNumber).
                orElseThrow(() -> new BusinessException(ResultCode.ORDER_NOT_FOUND));
    }

    /** 支付成功事件在本进程内直接交给票务出票；不再经 Kafka/发件箱。 */
    private OrderPaidEvent paidEvent(Order order, LocalDateTime payTime) {
        OrderItem item = order.getItems().getFirst();
        List<OrderPaidTicket> tickets = order.getTickets().stream().
                map(ticket -> new OrderPaidTicket(ticket.getTicketUserId(), ticket.getName(),
                        ticket.getIdNumber(), ticket.getSeatNo(), ticket.getSeatInfo())).
                toList();
        LocalDateTime eventPayTime = payTime == null ? LocalDateTime.now() : payTime;
        return new OrderPaidEvent(UUID.randomUUID().toString(), order.getOrderNumber(), order.getUserId(),
                order.getProgramId(), order.getProgramTitle(), order.getVenueName(), order.getShowTimeId(),
                order.getShowTime(), item.getCategoryId(), item.getCategoryName(), item.getPrice(),
                item.getQuantity(), order.getTotalAmount(), eventPayTime, tickets);
    }

    /**
     * 把业务异常码映射成固定的指标标签。
     * 只保留 success / status_invalid / stock_short / duplicate / error 五个值，
     * 不做“按异常码一码一标签”，否则指标基数会随错误码增长而失控。
     */
    private String createResult(int code) {
        if (code == ResultCode.STOCK_NOT_ENOUGH.getCode()) {
            return OrderMetrics.RESULT_STOCK_SHORT;
        }
        if (code == ResultCode.REPEAT_SUBMIT.getCode() || code == ResultCode.CONFLICT.getCode()) {
            return OrderMetrics.RESULT_DUPLICATE;
        }
        if (code == ResultCode.ORDER_STATUS_INVALID.getCode()) {
            return OrderMetrics.RESULT_STATUS_INVALID;
        }
        return OrderMetrics.RESULT_ERROR;
    }

    private OrderCreateCommand normalize(OrderCreateCommand command) {
        validateTicketUsers(command);
        SeatMode seatMode = parseSeatMode(command.seatMode());
        List<String> seats = command.seatNos() == null ? List.of() : command.seatNos();
        seatMode.validateSelection(seats, command.quantity());
        Long userId = command.userId() == null ? UserContext.requireUserId() : command.userId();
        return new OrderCreateCommand(userId, command.programId(), command.categoryId(), command.quantity(),
                List.copyOf(command.ticketUserIds()), command.clientToken().trim(), List.copyOf(seats),
                seatMode.name(), command.showTimeId());
    }

    /**
     * 跨字段业务规则：字段级约束（非空、数量范围、token 长度）已由入口 {@code @Valid} 校验，
     * 这里只校验字段之间的关系，不重复判空。
     */
    private void validateTicketUsers(OrderCreateCommand command) {
        if (command.ticketUserIds().size() != command.quantity()) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "购票人数量必须与购票数量一致");
        }
        if (new HashSet<>(command.ticketUserIds()).size() != command.ticketUserIds().size()) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "购票人不能重复");
        }
    }

    private SeatMode parseSeatMode(String seatMode) {
        if (seatMode == null || seatMode.isBlank()) {
            return SeatMode.NONE;
        }
        try {
            return SeatMode.valueOf(seatMode.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "不支持的选座模式：" + seatMode);
        }
    }
}
