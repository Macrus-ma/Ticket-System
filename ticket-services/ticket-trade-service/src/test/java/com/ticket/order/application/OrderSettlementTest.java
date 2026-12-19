package com.ticket.order.application;

import com.ticket.api.order.dto.OrderRefundLedgerCommand;
import com.ticket.api.order.enums.OrderStatus;
import com.ticket.common.core.api.ResultCode;
import com.ticket.common.core.exception.BusinessException;
import com.ticket.order.domain.model.Order;
import com.ticket.order.domain.model.OrderPage;
import com.ticket.order.domain.model.OrderRefundLedger;
import com.ticket.order.domain.model.OrderTicketUser;
import com.ticket.order.domain.repository.OrderRefundLedgerRepository;
import com.ticket.order.domain.repository.OrderRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class OrderSettlementTest {

    private static final String ORDER_NUMBER = "202612200001";

    private final FakeOrderRepository orders = new FakeOrderRepository();
    private final FakeLedgerRepository ledgers = new FakeLedgerRepository();
    private final OrderRefundService service = new OrderRefundService(orders, ledgers);

    @BeforeEach
    void setUp() {
        Order order = new Order();
        order.setOrderNumber(ORDER_NUMBER);
        order.setUserId(7L);
        order.setStatus(OrderStatus.PAID);
        order.setTotalAmount(new BigDecimal("100.00"));
        order.getTickets().add(new OrderTicketUser(1L, "甲", "123456789", "", ""));
        order.getTickets().add(new OrderTicketUser(2L, "乙", "987654321", "", ""));
        orders.save(order);
    }

    @Test
    @DisplayName("改签补款计入净实付并抬高票级退款上限，退差降低净实付且不计退票张数/状态")
    void adaptsTicketRefundCapToNetPaid() {
        service.applyChangeSupplement(new OrderChangeLedgerCommand(ORDER_NUMBER, "CHG-1", 11L, "T1",
                new BigDecimal("50.00"), LocalDateTime.now()));
        Order supplemented = orders.findByOrderNumber(ORDER_NUMBER).orElseThrow();
        assertThat(supplemented.netPaidAmount()).isEqualByComparingTo("150.00");
        assertThat(supplemented.getStatus()).isEqualTo(OrderStatus.PAID);
        assertThat(supplemented.getRefundedTicketCount()).isZero();

        service.applyTicketRefund(new OrderRefundLedgerCommand(ORDER_NUMBER, "TR-1", 11L, "T1",
                new BigDecimal("100.00"), BigDecimal.ZERO, LocalDateTime.now()));
        Order partial = orders.findByOrderNumber(ORDER_NUMBER).orElseThrow();
        assertThat(partial.getStatus()).isEqualTo(OrderStatus.PARTIALLY_REFUNDED);
        assertThat(partial.getRefundedAmount()).isEqualByComparingTo("100.00");
        assertThat(partial.getRefundedTicketCount()).isEqualTo(1);

        assertThatThrownBy(() -> service.applyTicketRefund(new OrderRefundLedgerCommand(ORDER_NUMBER, "TR-2",
                12L, "T2", new BigDecimal("51.00"), BigDecimal.ZERO, LocalDateTime.now())))
                .isInstanceOfSatisfying(BusinessException.class,
                        error -> assertThat(error.getCode()).isEqualTo(ResultCode.CONFLICT.getCode()));

        service.applyChangeRefund(new OrderChangeLedgerCommand(ORDER_NUMBER, "CHR-1", 11L, "T1",
                new BigDecimal("50.00"), LocalDateTime.now()));
        Order afterChangeRefund = orders.findByOrderNumber(ORDER_NUMBER).orElseThrow();
        assertThat(afterChangeRefund.netPaidAmount()).isEqualByComparingTo("100.00");
        assertThat(afterChangeRefund.getStatus()).isEqualTo(OrderStatus.PARTIALLY_REFUNDED);
        assertThat(afterChangeRefund.getRefundedTicketCount()).isEqualTo(1);
        assertThat(afterChangeRefund.getRefundedAmount()).isEqualByComparingTo("100.00");
        assertThat(ledgers.findById("CHG-1").orElseThrow().ledgerType())
                .isEqualTo(OrderRefundLedger.TYPE_CHANGE_SUPPLEMENT);
        assertThat(ledgers.findById("CHR-1").orElseThrow().ledgerType())
                .isEqualTo(OrderRefundLedger.TYPE_CHANGE_REFUND);
    }

    @Test
    @DisplayName("改签补款与退差台账按业务号幂等，重复提交不会重复累计")
    void changeLedgersAreIdempotentByBusinessNo() {
        service.applyChangeSupplement(new OrderChangeLedgerCommand(ORDER_NUMBER, "CHG-1", 11L, "T1",
                new BigDecimal("30.00"), LocalDateTime.now()));
        service.applyChangeSupplement(new OrderChangeLedgerCommand(ORDER_NUMBER, "CHG-1", 11L, "T1",
                new BigDecimal("30.00"), LocalDateTime.now()));
        service.applyChangeRefund(new OrderChangeLedgerCommand(ORDER_NUMBER, "CHR-1", 11L, "T1",
                new BigDecimal("10.00"), LocalDateTime.now()));
        service.applyChangeRefund(new OrderChangeLedgerCommand(ORDER_NUMBER, "CHR-1", 11L, "T1",
                new BigDecimal("10.00"), LocalDateTime.now()));

        Order order = orders.findByOrderNumber(ORDER_NUMBER).orElseThrow();
        assertThat(order.getChangeSupplementAmount()).isEqualByComparingTo("30.00");
        assertThat(order.getChangeRefundAmount()).isEqualByComparingTo("10.00");
        assertThat(ledgers.all()).hasSize(2);
    }

    @Test
    @DisplayName("全退判定使用净实付而不是初始订单总额")
    void allRefundedUsesNetPaid() {
        service.applyChangeSupplement(new OrderChangeLedgerCommand(ORDER_NUMBER, "CHG-1", 11L, "T1",
                new BigDecimal("50.00"), LocalDateTime.now()));
        service.applyChangeRefund(new OrderChangeLedgerCommand(ORDER_NUMBER, "CHR-1", 11L, "T1",
                new BigDecimal("40.00"), LocalDateTime.now()));
        Order order = orders.findByOrderNumber(ORDER_NUMBER).orElseThrow();
        assertThat(order.netPaidAmount()).isEqualByComparingTo("110.00");
        service.applyTicketRefund(new OrderRefundLedgerCommand(ORDER_NUMBER, "TR-1", 11L, "T1",
                new BigDecimal("110.00"), BigDecimal.ZERO, LocalDateTime.now()));
        Order refunded = orders.findByOrderNumber(ORDER_NUMBER).orElseThrow();
        assertThat(refunded.getStatus()).isEqualTo(OrderStatus.REFUNDED);
        assertThat(refunded.getRefundedAmount()).isEqualByComparingTo("110.00");
    }

    @Test
    @DisplayName("无改签订单仍按原实付累计退款，行为保持兼容")
    void plainOrderRefundBehaviorUnchanged() {
        service.applyTicketRefund(new OrderRefundLedgerCommand(ORDER_NUMBER, "TR-1", 11L, "T1",
                new BigDecimal("30.00"), new BigDecimal("5.00"), LocalDateTime.now()));
        Order order = orders.findByOrderNumber(ORDER_NUMBER).orElseThrow();
        assertThat(order.getStatus()).isEqualTo(OrderStatus.PARTIALLY_REFUNDED);
        assertThat(order.getRefundedAmount()).isEqualByComparingTo("30.00");
        assertThat(order.getRefundedTicketCount()).isEqualTo(1);
    }

    private static final class FakeOrderRepository implements OrderRepository {

        private final List<Order> orders = new ArrayList<>();

        @Override
        public void save(Order order) {
            orders.removeIf(existing -> existing.getOrderNumber().equals(order.getOrderNumber()));
            orders.add(order);
        }

        @Override
        public Optional<Order> findByOrderNumber(String orderNumber) {
            return orders.stream().filter(order -> order.getOrderNumber().equals(orderNumber)).findFirst();
        }

        @Override
        public Optional<Order> lockByOrderNumber(String orderNumber) {
            return findByOrderNumber(orderNumber);
        }

        @Override
        public boolean applyRefund(String orderNumber, int expectedStatus, int newStatus,
                                   BigDecimal amount, int ticketCount) {
            Order order = findByOrderNumber(orderNumber).orElse(null);
            if (order == null) {
                return false;
            }
            order.setStatus(OrderStatus.of(newStatus));
            return true;
        }

        @Override
        public boolean applyChangeSupplement(String orderNumber, BigDecimal amount) {
            Order order = findByOrderNumber(orderNumber).orElse(null);
            if (order == null || (order.getStatus() != OrderStatus.PAID
                    && order.getStatus() != OrderStatus.PARTIALLY_REFUNDED)) {
                return false;
            }
            order.setChangeSupplementAmount(order.getChangeSupplementAmount().add(amount));
            return true;
        }

        @Override
        public boolean applyChangeRefund(String orderNumber, BigDecimal amount) {
            Order order = findByOrderNumber(orderNumber).orElse(null);
            if (order == null || (order.getStatus() != OrderStatus.PAID
                    && order.getStatus() != OrderStatus.PARTIALLY_REFUNDED)) {
                return false;
            }
            BigDecimal refunded = order.getRefundedAmount() == null ? BigDecimal.ZERO : order.getRefundedAmount();
            if (order.netPaidAmount().subtract(refunded).compareTo(amount) < 0) {
                return false;
            }
            order.setChangeRefundAmount(order.getChangeRefundAmount().add(amount));
            return true;
        }

        @Override
        public Optional<LocalDateTime> findCreateTime(String orderNumber) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Optional<Order> findStatusByOrderNumber(String orderNumber) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Optional<Order> findByClientToken(Long userId, String clientToken) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Optional<Order> findLatestByUserId(Long userId) {
            throw new UnsupportedOperationException();
        }

        @Override
        public OrderPage pageByUserId(Long userId, Integer status, int page, int size) {
            throw new UnsupportedOperationException();
        }

        @Override
        public List<Order> findCreatedBetween(LocalDateTime from, LocalDateTime to,
                                              LocalDateTime cursorCreateTime, String cursorOrderNumber,
                                              int limit) {
            throw new UnsupportedOperationException();
        }

        @Override
        public List<Order> findPaidAfter(LocalDateTime fromPayTime, LocalDateTime afterPayTime,
                                         String afterOrderNumber, int limit) {
            throw new UnsupportedOperationException();
        }

        @Override
        public List<String> findExpired(LocalDateTime now, int limit) {
            throw new UnsupportedOperationException();
        }

        @Override
        public boolean cancelExpired(String orderNumber, LocalDateTime now) {
            throw new UnsupportedOperationException();
        }

        @Override
        public boolean cancel(String orderNumber, LocalDateTime cancelTime) {
            throw new UnsupportedOperationException();
        }

        @Override
        public boolean markPaid(String orderNumber, LocalDateTime payTime) {
            throw new UnsupportedOperationException();
        }

        @Override
        public boolean markRefunded(String orderNumber) {
            throw new UnsupportedOperationException();
        }
    }

    private static final class FakeLedgerRepository implements OrderRefundLedgerRepository {

        private final List<OrderRefundLedger> ledgers = new ArrayList<>();

        @Override
        public Optional<OrderRefundLedger> findByTicketRefundNo(String ticketRefundNo) {
            return ledgers.stream().filter(ledger -> ledger.ticketRefundNo().equals(ticketRefundNo)).findFirst();
        }

        @Override
        public void insert(OrderRefundLedger ledger) {
            ledgers.add(ledger);
        }

        Optional<OrderRefundLedger> findById(String bizNo) {
            return findByTicketRefundNo(bizNo);
        }

        List<OrderRefundLedger> all() {
            return ledgers;
        }
    }
}
