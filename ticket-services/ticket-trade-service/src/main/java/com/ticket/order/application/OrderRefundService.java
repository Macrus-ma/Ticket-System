package com.ticket.order.application;

import com.ticket.api.order.dto.OrderRefundLedgerCommand;
import com.ticket.api.order.enums.OrderStatus;
import com.ticket.common.core.api.ResultCode;
import com.ticket.common.core.exception.BusinessException;
import com.ticket.order.domain.model.Order;
import com.ticket.order.domain.model.OrderRefundLedger;
import com.ticket.order.domain.repository.OrderRefundLedgerRepository;
import com.ticket.order.domain.repository.OrderRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.Optional;

/**
 * 订单退款台账落地：对订单行加锁后按业务号幂等，累计退款金额/张数并迁移到
 * 部分退款或已退款。票务服务的补偿任务可安全重复调用。
 * 改签补款/退差走独立台账类型，只调整净实付口径，不改变订单状态与退票张数。
 */
@Service
@RequiredArgsConstructor
public class OrderRefundService {

    private final OrderRepository orders;
    private final OrderRefundLedgerRepository ledgers;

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
        BigDecimal netPaid = order.netPaidAmount();
        BigDecimal newAmount = refundedAmount.add(command.refundAmount());
        if (newAmount.compareTo(netPaid) > 0) {
            throw new BusinessException(ResultCode.CONFLICT, "累计退款金额不能超过订单净实付金额");
        }
        boolean allRefunded = refundedCount + 1 >= totalTickets
                || newAmount.compareTo(netPaid) >= 0;
        order.applyTicketRefund(command.refundAmount(), 1, allRefunded);
        LocalDateTime refundedAt = command.refundedAt() == null ? LocalDateTime.now() : command.refundedAt();
        ledgers.insert(new OrderRefundLedger(null, command.orderNumber(), command.ticketRefundNo(),
                OrderRefundLedger.TYPE_TICKET_REFUND, command.ticketId(), command.ticketCode(),
                command.refundAmount(), command.feeAmount(), refundedAt, null));
        if (!orders.applyRefund(command.orderNumber(), expected.getCode(), order.getStatus().getCode(),
                command.refundAmount(), 1)) {
            throw new BusinessException(ResultCode.ORDER_STATUS_INVALID, "订单退款状态已变化，请重试");
        }
        return orders.findByOrderNumber(command.orderNumber()).
                orElseThrow(() -> new IllegalStateException("订单退款台账更新后查询不到订单"));
    }

    @Transactional
    public Order applyChangeSupplement(OrderChangeLedgerCommand command) {
        return applyChangeLedger(command, OrderRefundLedger.TYPE_CHANGE_SUPPLEMENT);
    }

    @Transactional
    public Order applyChangeRefund(OrderChangeLedgerCommand command) {
        return applyChangeLedger(command, OrderRefundLedger.TYPE_CHANGE_REFUND);
    }

    private Order applyChangeLedger(OrderChangeLedgerCommand command, String ledgerType) {
        Order order = orders.lockByOrderNumber(command.orderNumber()).
                orElseThrow(() -> new BusinessException(ResultCode.ORDER_NOT_FOUND));
        Optional<OrderRefundLedger> existing = ledgers.findByTicketRefundNo(command.bizNo());
        if (existing.isPresent()) {
            OrderRefundLedger ledger = existing.get();
            String existingType = ledger.ledgerType() == null
                    ? OrderRefundLedger.TYPE_TICKET_REFUND : ledger.ledgerType();
            if (!ledger.orderNumber().equals(command.orderNumber())
                    || !existingType.equals(ledgerType)) {
                throw new BusinessException(ResultCode.CONFLICT, "业务台账单号已被其他订单或类型占用");
            }
            return orders.findByOrderNumber(command.orderNumber()).orElse(order);
        }
        OrderStatus expected = order.getStatus();
        if (expected != OrderStatus.PAID && expected != OrderStatus.PARTIALLY_REFUNDED) {
            throw new BusinessException(ResultCode.ORDER_STATUS_INVALID, "订单当前状态不允许登记改签台账");
        }
        BigDecimal amount = command.amount();
        if (amount == null || amount.signum() <= 0) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "改签台账金额必须大于 0");
        }
        if (OrderRefundLedger.TYPE_CHANGE_SUPPLEMENT.equals(ledgerType)) {
            if (!orders.applyChangeSupplement(command.orderNumber(), amount)) {
                throw new BusinessException(ResultCode.CONFLICT, "订单改签补款累计失败，请重试");
            }
        } else if (OrderRefundLedger.TYPE_CHANGE_REFUND.equals(ledgerType)) {
            BigDecimal refunded = order.getRefundedAmount() == null ? BigDecimal.ZERO : order.getRefundedAmount();
            if (order.netPaidAmount().subtract(refunded).compareTo(amount) < 0) {
                throw new BusinessException(ResultCode.CONFLICT, "改签退差金额超过订单可退余额");
            }
            if (!orders.applyChangeRefund(command.orderNumber(), amount)) {
                throw new BusinessException(ResultCode.CONFLICT, "订单改签退差累计失败，请重试");
            }
        } else {
            throw new IllegalArgumentException("未知改签台账类型 " + ledgerType);
        }
        LocalDateTime occurredAt = command.occurredAt() == null ? LocalDateTime.now() : command.occurredAt();
        ledgers.insert(new OrderRefundLedger(null, command.orderNumber(), command.bizNo(), ledgerType,
                command.ticketId(), command.ticketCode(), amount, BigDecimal.ZERO, occurredAt, null));
        return orders.findByOrderNumber(command.orderNumber()).
                orElseThrow(() -> new IllegalStateException("订单改签台账更新后查询不到订单"));
    }
}
