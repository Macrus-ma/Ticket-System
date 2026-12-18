package com.ticket.order.application;

import com.ticket.api.order.dto.OrderRefundLedgerCommand;
import com.ticket.api.order.enums.OrderStatus;
import com.ticket.common.core.api.ResultCode;
import com.ticket.common.core.exception.BusinessException;
import com.ticket.order.domain.model.Order;
import com.ticket.order.domain.model.OrderRefundLedger;
import com.ticket.order.domain.repository.OrderRefundLedgerRepository;
import com.ticket.order.domain.repository.OrderRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.Optional;

/**
 * 按票退款台账落地：对订单行加锁后按 ticketRefundNo 幂等，累计退款金额/张数并迁移到
 * 部分退款或已退款。票务服务的补偿任务可安全重复调用。
 */
@Service
public class OrderRefundService {

    private final OrderRepository orders;
    private final OrderRefundLedgerRepository ledgers;

    public OrderRefundService(OrderRepository orders, OrderRefundLedgerRepository ledgers) {
        this.orders = orders;
        this.ledgers = ledgers;
    }

    @Transactional
    public Order applyTicketRefund(OrderRefundLedgerCommand command) {
        Order order = orders.lockByOrderNumber(command.orderNumber()).
                orElseThrow(() -> new BusinessException(ResultCode.ORDER_NOT_FOUND));
        Optional<OrderRefundLedger> existing = ledgers.findByTicketRefundNo(command.ticketRefundNo());
        if (existing.isPresent()) {
            if (!existing.get().orderNumber().equals(command.orderNumber())) {
                throw new BusinessException(ResultCode.CONFLICT, "退款台账单号已被其他订单占用");
            }
            return orders.findByOrderNumber(command.orderNumber()).orElse(order);
        }
        OrderStatus expected = order.getStatus();
        if (expected != OrderStatus.PAID && expected != OrderStatus.PARTIALLY_REFUNDED) {
            throw new BusinessException(ResultCode.ORDER_STATUS_INVALID, "订单当前状态不允许登记按票退款");
        }
        int totalTickets = order.getTickets().size();
        int refundedCount = order.getRefundedTicketCount() == null ? 0 : order.getRefundedTicketCount();
        if (refundedCount + 1 > totalTickets) {
            throw new BusinessException(ResultCode.CONFLICT, "退款张数超过订单票数");
        }
        BigDecimal refundedAmount = order.getRefundedAmount() == null ? BigDecimal.ZERO : order.getRefundedAmount();
        BigDecimal newAmount = refundedAmount.add(command.refundAmount());
        if (newAmount.compareTo(order.getTotalAmount()) > 0) {
            throw new BusinessException(ResultCode.CONFLICT, "累计退款金额不能超过订单实付金额");
        }
        boolean allRefunded = refundedCount + 1 >= totalTickets
                || newAmount.compareTo(order.getTotalAmount()) >= 0;
        order.applyTicketRefund(command.refundAmount(), 1, allRefunded);
        LocalDateTime refundedAt = command.refundedAt() == null ? LocalDateTime.now() : command.refundedAt();
        ledgers.insert(new OrderRefundLedger(null, command.orderNumber(), command.ticketRefundNo(),
                command.ticketId(), command.ticketCode(), command.refundAmount(), command.feeAmount(),
                refundedAt, null));
        if (!orders.applyRefund(command.orderNumber(), expected.getCode(), order.getStatus().getCode(),
                command.refundAmount(), 1)) {
            throw new BusinessException(ResultCode.ORDER_STATUS_INVALID, "订单退款状态已变化，请重试");
        }
        return orders.findByOrderNumber(command.orderNumber()).
                orElseThrow(() -> new IllegalStateException("订单退款台账更新后查询不到订单"));
    }
}
