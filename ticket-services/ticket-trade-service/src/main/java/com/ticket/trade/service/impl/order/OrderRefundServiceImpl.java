package com.ticket.trade.service.impl.order;

import com.ticket.api.order.dto.OrderRefundLedgerCommand;
import com.ticket.api.order.enums.OrderStatus;
import com.ticket.common.core.api.ResultCode;
import com.ticket.common.core.exception.BusinessException;
import com.ticket.trade.dto.order.OrderChangeLedgerCommand;
import com.ticket.trade.entity.order.Order;
import com.ticket.trade.entity.order.OrderRefundLedger;
import com.ticket.trade.mapper.order.OrderRefundLedgerMapper;
import com.ticket.trade.repository.order.OrderRepository;
import com.ticket.trade.rule.order.OrderAmounts;
import com.ticket.trade.rule.order.OrderStateMachine;
import com.ticket.trade.service.order.OrderRefundService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.Objects;
import java.util.Optional;

/**
 * 订单退款台账落地：对订单行加锁后按业务号幂等，累计退款金额/张数并迁移到
 * 部分退款或已退款。票务服务的补偿任务可安全重复调用。
 * 改签补款/退差走独立台账类型，只调整净实付口径，不改变订单状态与退票张数。
 */
@Service
@RequiredArgsConstructor
public class OrderRefundServiceImpl implements OrderRefundService {

    private final OrderRepository orderRepository;
    private final OrderRefundLedgerMapper orderRefundLedgerMapper;

    @Override
    @Transactional
    public Order applyTicketRefund(OrderRefundLedgerCommand command) {
        Order order = orderRepository.lockByOrderNumber(command.orderNumber()).
                orElseThrow(() -> new BusinessException(ResultCode.ORDER_NOT_FOUND));
        Optional<OrderRefundLedger> existing = orderRefundLedgerMapper.findByTicketRefundNo(command.orderNumber(), command.ticketRefundNo());
        if (existing.isPresent()) {
            OrderRefundLedger ledger = existing.get();
            if (!ledger.getOrderNumber().equals(command.orderNumber())
                    || !Objects.equals(ledger.getTicketId(), command.ticketId())
                    || ledger.getRefundAmount().compareTo(command.refundAmount()) != 0
                    || (ledger.getLedgerType() != null && !OrderRefundLedger.TYPE_TICKET_REFUND.equals(ledger.getLedgerType()))) {
                throw new BusinessException(ResultCode.CONFLICT, "退款台账单号已被其他订单占用");
            }
            return orderRepository.findByOrderNumber(command.orderNumber()).orElse(order);
        }
        OrderStatus expected = order.getStatus();
        if (expected != OrderStatus.PAID && expected != OrderStatus.PARTIALLY_REFUNDED) {
            throw new BusinessException(ResultCode.ORDER_STATUS_INVALID, "订单当前状态不允许登记按票退款");
        }
        applyRefundAmount(order, command.refundAmount());
        insertRefundLedger(command);

        if (!orderRepository.applyRefund(command.orderNumber(), expected.getCode(), order.getStatus().getCode(),
                command.refundAmount(), 1)) {
            throw new BusinessException(ResultCode.ORDER_STATUS_INVALID, "订单退款状态已变化，请重试");
        }
        return orderRepository.findByOrderNumber(command.orderNumber()).
                orElseThrow(() -> new IllegalStateException("订单退款台账更新后查询不到订单"));
    }

    /** 票数全部退完或实退金额达到净实付，任一条件满足即完成全退。 */
    private void applyRefundAmount(Order order, BigDecimal amount) {
        int totalTickets = order.getTickets().size();
        int refundedCount = order.getRefundedTicketCount() == null ? 0 : order.getRefundedTicketCount();
        if (refundedCount + 1 > totalTickets) {
            throw new BusinessException(ResultCode.CONFLICT, "退款张数超过订单票数");
        }
        BigDecimal refundedAmount = order.getRefundedAmount() == null ? BigDecimal.ZERO : order.getRefundedAmount();
        BigDecimal netPaid = OrderAmounts.netPaidAmount(order);
        BigDecimal newAmount = refundedAmount.add(amount);
        if (newAmount.compareTo(netPaid) > 0) {
            throw new BusinessException(ResultCode.CONFLICT, "累计退款金额不能超过订单净实付金额");
        }
        boolean allRefunded = refundedCount + 1 >= totalTickets
                || newAmount.compareTo(netPaid) >= 0;
        OrderStatus target = allRefunded ? OrderStatus.REFUNDED : OrderStatus.PARTIALLY_REFUNDED;
        OrderStateMachine.requireTransition(order.getStatus(), target);
        order.setStatus(target);
        order.setRefundedAmount(newAmount);
        order.setRefundedTicketCount(refundedCount + 1);
    }

    private void insertRefundLedger(OrderRefundLedgerCommand command) {
        LocalDateTime refundedAt = command.refundedAt() == null ? LocalDateTime.now() : command.refundedAt();
        orderRefundLedgerMapper.insert(OrderRefundLedger.builder().
                orderNumber(command.orderNumber()).
                ticketRefundNo(command.ticketRefundNo()).
                ledgerType(OrderRefundLedger.TYPE_TICKET_REFUND).
                ticketId(command.ticketId()).
                ticketCode(command.ticketCode()).
                refundAmount(command.refundAmount()).
                feeAmount(command.feeAmount()).
                refundedAt(refundedAt).
                build());
    }

    @Override
    @Transactional
    public Order applyChangeSupplement(OrderChangeLedgerCommand command) {
        return applyChangeLedger(command, OrderRefundLedger.TYPE_CHANGE_SUPPLEMENT);
    }

    @Override
    @Transactional
    public Order applyChangeRefund(OrderChangeLedgerCommand command) {
        return applyChangeLedger(command, OrderRefundLedger.TYPE_CHANGE_REFUND);
    }

    private Order applyChangeLedger(OrderChangeLedgerCommand command, String ledgerType) {
        Order order = orderRepository.lockByOrderNumber(command.orderNumber()).
                orElseThrow(() -> new BusinessException(ResultCode.ORDER_NOT_FOUND));
        Optional<OrderRefundLedger> existing = orderRefundLedgerMapper.findByTicketRefundNo(command.orderNumber(), command.bizNo());
        if (existing.isPresent()) {
            OrderRefundLedger ledger = existing.get();
            String existingType = ledger.getLedgerType() == null
                    ? OrderRefundLedger.TYPE_TICKET_REFUND : ledger.getLedgerType();
            if (!ledger.getOrderNumber().equals(command.orderNumber())
                    || !existingType.equals(ledgerType)
                    || !Objects.equals(ledger.getTicketId(), command.ticketId())
                    || ledger.getRefundAmount().compareTo(command.amount()) != 0) {
                throw new BusinessException(ResultCode.CONFLICT, "业务台账单号已被其他订单或类型占用");
            }
            return orderRepository.findByOrderNumber(command.orderNumber()).orElse(order);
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
            if (!orderRepository.applyChangeSupplement(command.orderNumber(), amount)) {
                throw new BusinessException(ResultCode.CONFLICT, "订单改签补款累计失败，请重试");
            }
        } else if (OrderRefundLedger.TYPE_CHANGE_REFUND.equals(ledgerType)) {
            BigDecimal refunded = order.getRefundedAmount() == null ? BigDecimal.ZERO : order.getRefundedAmount();
            if (OrderAmounts.netPaidAmount(order).subtract(refunded).compareTo(amount) < 0) {
                throw new BusinessException(ResultCode.CONFLICT, "改签退差金额超过订单可退余额");
            }
            if (!orderRepository.applyChangeRefund(command.orderNumber(), amount)) {
                throw new BusinessException(ResultCode.CONFLICT, "订单改签退差累计失败，请重试");
            }
        } else {
            throw new IllegalArgumentException("未知改签台账类型 " + ledgerType);
        }
        LocalDateTime occurredAt = command.occurredAt() == null ? LocalDateTime.now() : command.occurredAt();
        orderRefundLedgerMapper.insert(OrderRefundLedger.builder().
                orderNumber(command.orderNumber()).
                ticketRefundNo(command.bizNo()).
                ledgerType(ledgerType).
                ticketId(command.ticketId()).
                ticketCode(command.ticketCode()).
                refundAmount(amount).
                feeAmount(BigDecimal.ZERO).
                refundedAt(occurredAt).
                build());
        return orderRepository.findByOrderNumber(command.orderNumber()).
                orElseThrow(() -> new IllegalStateException("订单改签台账更新后查询不到订单"));
    }
}
