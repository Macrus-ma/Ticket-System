package com.ticket.ticket.application;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ticket.api.order.enums.OrderStatus;
import com.ticket.api.pay.client.PayClient;
import com.ticket.api.pay.dto.ChangePayCreateCommand;
import com.ticket.api.pay.dto.PayBillDTO;
import com.ticket.api.pay.dto.PayCreateCommand;
import com.ticket.api.pay.dto.RefundBillDTO;
import com.ticket.api.pay.dto.RefundCommand;
import com.ticket.api.pay.enums.PayStatus;
import com.ticket.api.program.client.ProgramClient;
import com.ticket.api.program.dto.ProgramDTO;
import com.ticket.api.program.dto.SeatConfirmRequest;
import com.ticket.api.program.dto.ShowTimeDTO;
import com.ticket.api.program.dto.StockDeductRequest;
import com.ticket.api.program.dto.StockDeductResult;
import com.ticket.api.program.dto.StockLogDTO;
import com.ticket.api.program.dto.StockReleaseRequest;
import com.ticket.api.program.dto.TicketCategoryDTO;
import com.ticket.api.program.dto.TicketStockDeductRequest;
import com.ticket.api.program.dto.TicketStockReleaseRequest;
import com.ticket.api.program.enums.SeatMode;
import com.ticket.common.core.api.Result;
import com.ticket.common.core.api.ResultCode;
import com.ticket.common.core.exception.BusinessException;
import com.ticket.order.application.OrderChangeLedgerCommand;
import com.ticket.order.application.OrderRefundService;
import com.ticket.order.domain.model.Order;
import com.ticket.order.domain.model.OrderPage;
import com.ticket.order.domain.model.OrderRefundLedger;
import com.ticket.order.domain.model.OrderTicketUser;
import com.ticket.order.domain.repository.OrderRefundLedgerRepository;
import com.ticket.order.domain.repository.OrderRepository;
import com.ticket.ticket.domain.model.QuotaHolder;
import com.ticket.ticket.domain.model.Ticket;
import com.ticket.ticket.domain.model.TicketChange;
import com.ticket.ticket.domain.repository.QuotaRepository;
import com.ticket.ticket.domain.repository.TicketChangeRepository;
import com.ticket.ticket.domain.repository.TicketRepository;
import com.ticket.ticket.infrastructure.config.TicketProperties;
import com.ticket.trade.notification.application.NotificationOutboxService;
import com.ticket.trade.notification.domain.model.NotificationOutboxEvent;
import com.ticket.trade.notification.domain.repository.NotificationOutboxRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TicketChangeSettlementTest {

    private static final String ORDER_NUMBER = "202612200001";
    private static final String GENE = "0001";
    private static final String TICKET_CODE = "TICKET0000000001";
    private static final Long TICKET_ID = 11L;
    private static final Long TICKET_USER_ID = 21L;
    private static final Long USER_ID = 7L;
    private static final Long PROGRAM_ID = 1001L;

    private final FakeTicketRepository tickets = new FakeTicketRepository();
    private final FakeTicketChangeRepository changes = new FakeTicketChangeRepository();
    private final FakeQuotaRepository quotaRepository = new FakeQuotaRepository();
    private final FakeProgramClient programClient = new FakeProgramClient();
    private final FakePayClient payClient = new FakePayClient();
    private final FakeOrderRepository orders = new FakeOrderRepository();
    private final FakeLedgerRepository ledgers = new FakeLedgerRepository();
    private final FakeOutboxRepository outbox = new FakeOutboxRepository();
    private final TicketProperties properties = new TicketProperties();
    private final List<ShowTimeDTO> shows = new ArrayList<>();
    private final List<TicketCategoryDTO> categories = new ArrayList<>();
    private TicketChangeService service;
    private LocalDateTime now;

    @BeforeEach
    void setUp() {
        now = LocalDateTime.now();
        shows.add(new ShowTimeDTO(3001L, PROGRAM_ID, now.plusDays(10), 1));
        shows.add(new ShowTimeDTO(3002L, PROGRAM_ID, now.plusDays(11), 1));
        categories.add(new TicketCategoryDTO(2001L, PROGRAM_ID, "看台票 680", new BigDecimal("680.00"),
                100, 100, 1, 3001L));
        categories.add(new TicketCategoryDTO(2002L, PROGRAM_ID, "内场票 1280", new BigDecimal("1280.00"),
                100, 100, 1, 3001L));
        categories.add(new TicketCategoryDTO(2011L, PROGRAM_ID, "看台票 680", new BigDecimal("680.00"),
                100, 100, 1, 3002L));
        categories.add(new TicketCategoryDTO(2012L, PROGRAM_ID, "内场票 1280", new BigDecimal("1280.00"),
                100, 100, 1, 3002L));
        programClient.configure(shows, categories);
        configureTicket(new BigDecimal("680.00"), 2001L, "看台票 680", Ticket.STATUS_VALID, 0);
        quotaRepository.addConfirmed(ORDER_NUMBER, TICKET_USER_ID, USER_ID, 3001L, "HASH21");
        NotificationOutboxService outboxService = new NotificationOutboxService(outbox,
                new ObjectMapper().findAndRegisterModules());
        OrderRefundService orderRefundService = new OrderRefundService(orders, ledgers);
        TicketChangePersistenceService persistence = new TicketChangePersistenceService(
                tickets, changes, outboxService, orderRefundService);
        QuotaReservationService quotaService = new QuotaReservationService(quotaRepository, null);
        service = new TicketChangeService(tickets, changes, persistence, programClient, quotaService,
                properties, payClient);
    }

    @Test
    @DisplayName("同节目不同票档/场次可改签，服务端计算差额并在待补款前锁定目标库存")
    void allowsDifferentCategoryAndPriceThenWaitsForSupplement() {
        List<TicketChangeService.ChangeOption> options = service.listChangeOptions(TICKET_CODE, USER_ID);
        assertThat(options).anySatisfy(option -> {
            assertThat(option.showTimeId()).isEqualTo(3001L);
            assertThat(option.categoryId()).isEqualTo(2002L);
            assertThat(option.priceDiff()).isEqualByComparingTo("600.00");
        });
        assertThat(options).noneMatch(option -> option.showTimeId().equals(3001L)
                && option.categoryId().equals(2001L));

        TicketChange change = service.requestChange(TICKET_CODE, USER_ID, 3001L, 2002L, null, "MOCK");

        assertThat(change.status()).isEqualTo(TicketChange.STATUS_PENDING_PAY);
        assertThat(change.fromPrice()).isEqualByComparingTo("680.00");
        assertThat(change.toPrice()).isEqualByComparingTo("1280.00");
        assertThat(change.priceDiff()).isEqualByComparingTo("600.00");
        assertThat(change.payChannel()).isEqualTo("MOCK");
        assertThat(change.payBillNo()).startsWith("PC").endsWith(GENE).contains(change.changeNo());
        assertThat(change.payExpireAt()).isAfter(now);
        assertThat(tickets.findByTicketCode(TICKET_CODE).orElseThrow().status())
                .isEqualTo(Ticket.STATUS_CHANGING);
        assertThat(programClient.deductRequests).hasSize(1);
        assertThat(programClient.deductRequests.getFirst().categoryId()).isEqualTo(2002L);
        assertThat(programClient.deductRequests.getFirst().operationId()).isEqualTo("CHD-" + change.changeNo());
        assertThat(programClient.releaseRequests).isEmpty();
        assertThat(payClient.changePaymentCommands).hasSize(1);
        assertThat(payClient.changePaymentCommands.getFirst().amount()).isEqualByComparingTo("600.00");
        assertThat(ledgers.all()).isEmpty();
        assertThat(tickets.findByTicketCode(TICKET_CODE).orElseThrow().price())
                .isEqualByComparingTo("680.00");
    }

    @Test
    @DisplayName("补款成功完成换票：释放原库存、迁移额度、更新票面价格并累计订单净实付台账")
    void supplementSuccessSwapsTicketAndBooksLedger() {
        TicketChange pending = service.requestChange(TICKET_CODE, USER_ID, 3002L, 2012L, null, "MOCK");
        payClient.markPaid(pending.payBillNo());

        service.pollPendingPay(changes.findByChangeNo(pending.changeNo()).orElseThrow());

        TicketChange success = changes.findByChangeNo(pending.changeNo()).orElseThrow();
        assertThat(success.status()).isEqualTo(TicketChange.STATUS_SUCCESS);
        assertThat(success.paidTime()).isNotNull();
        Ticket ticket = tickets.findByTicketCode(TICKET_CODE).orElseThrow();
        assertThat(ticket.showTimeId()).isEqualTo(3002L);
        assertThat(ticket.categoryId()).isEqualTo(2012L);
        assertThat(ticket.categoryName()).isEqualTo("内场票 1280");
        assertThat(ticket.price()).isEqualByComparingTo("1280.00");
        assertThat(ticket.status()).isEqualTo(Ticket.STATUS_VALID);
        assertThat(ticket.changeCount()).isEqualTo(1);
        assertThat(ticket.seatInfo()).isNotBlank();
        assertThat(programClient.releaseRequests).anySatisfy(request -> {
            assertThat(request.operationId()).isEqualTo("CHR-" + pending.changeNo());
            assertThat(request.categoryId()).isEqualTo(2001L);
            assertThat(request.showTimeId()).isEqualTo(3001L);
        });
        assertThat(quotaRepository.holder(ORDER_NUMBER, TICKET_USER_ID).showTimeId()).isEqualTo(3002L);
        Order order = orders.findByOrderNumber(ORDER_NUMBER).orElseThrow();
        assertThat(order.getChangeSupplementAmount()).isEqualByComparingTo("600.00");
        assertThat(order.netPaidAmount()).isEqualByComparingTo("1280.00");
        assertThat(order.getStatus()).isEqualTo(OrderStatus.PAID);
        assertThat(order.getRefundedTicketCount()).isZero();
        assertThat(ledgers.all()).hasSize(1);
        OrderRefundLedger ledger = ledgers.all().getFirst();
        assertThat(ledger.ledgerType()).isEqualTo(OrderRefundLedger.TYPE_CHANGE_SUPPLEMENT);
        assertThat(ledger.ticketRefundNo()).isEqualTo(pending.changeNo());
        assertThat(ledger.refundAmount()).isEqualByComparingTo("600.00");
        assertThat(outbox.events).hasSize(1);
        assertThat(outbox.events.getFirst().eventType()).isEqualTo("TICKET_CHANGED");

        service.pollPendingPay(success);
        service.process(success);
        assertThat(ledgers.all()).hasSize(1);
        assertThat(outbox.events).hasSize(1);
        assertThatThrownBy(() -> service.requestChange(TICKET_CODE, USER_ID, 3001L, 2001L, null, null))
                .isInstanceOfSatisfying(BusinessException.class,
                        error -> assertThat(error.getCode()).isEqualTo(ResultCode.TICKET_CHANGE_NOT_ALLOWED.getCode()));
    }

    @Test
    @DisplayName("票价差为 0 时无需支付直接换票成功")
    void zeroDiffCompletesWithoutPayment() {
        TicketChange change = service.requestChange(TICKET_CODE, USER_ID, 3002L, 2011L, null, null);

        assertThat(change.status()).isEqualTo(TicketChange.STATUS_SUCCESS);
        assertThat(change.priceDiff()).isEqualByComparingTo("0.00");
        assertThat(payClient.changePaymentCommands).isEmpty();
        assertThat(payClient.refundCommands).isEmpty();
        assertThat(ledgers.all()).isEmpty();
        Ticket ticket = tickets.findByTicketCode(TICKET_CODE).orElseThrow();
        assertThat(ticket.showTimeId()).isEqualTo(3002L);
        assertThat(ticket.categoryId()).isEqualTo(2011L);
        assertThat(ticket.price()).isEqualByComparingTo("680.00");
        assertThat(ticket.changeCount()).isEqualTo(1);
        assertThat(quotaRepository.holder(ORDER_NUMBER, TICKET_USER_ID).showTimeId()).isEqualTo(3002L);
        assertThat(programClient.releaseRequests).hasSize(1);
        assertThat(orders.findByOrderNumber(ORDER_NUMBER).orElseThrow().getStatus()).isEqualTo(OrderStatus.PAID);
    }

    @Test
    @DisplayName("应退差价先完成换票再走独立退差子流程，临时失败重试成功后写改签退差台账")
    void negativeDiffCompletesSuccessThenRetriesRefundSubflow() {
        configureTicket(new BigDecimal("1280.00"), 2002L, "内场票 1280", Ticket.STATUS_VALID, 0);
        payClient.enqueueRefundError(new IllegalStateException("支付服务暂不可用"));

        TicketChange change = service.requestChange(TICKET_CODE, USER_ID, 3002L, 2011L, null, null);

        assertThat(change.status()).isEqualTo(TicketChange.STATUS_SUCCESS);
        assertThat(change.priceDiff()).isEqualByComparingTo("-600.00");
        assertThat(change.refundStatus()).isEqualTo(TicketChange.REFUND_STATUS_PROCESSING);
        assertThat(change.refundPurpose()).isEqualTo(TicketChange.REFUND_PURPOSE_CHANGE_REFUND);
        assertThat(change.refundRequestNo()).endsWith(GENE).contains(change.changeNo());
        assertThat(change.retryCount()).isEqualTo(1);
        assertThat(change.refundFailReason()).isEmpty();
        Order beforeRefund = orders.findByOrderNumber(ORDER_NUMBER).orElseThrow();
        assertThat(beforeRefund.getChangeRefundAmount()).isEqualByComparingTo("0.00");
        assertThat(ledgers.all()).isEmpty();
        assertThat(payClient.refundCommands).hasSize(1);
        RefundCommand first = payClient.refundCommands.getFirst();
        assertThat(first.amount()).isEqualByComparingTo("600.00");
        assertThat(first.refundRequestNo()).isEqualTo(change.refundRequestNo());
        assertThat(first.bizType()).isEqualTo("CHANGE_REFUND");
        assertThat(first.bizNo()).isEqualTo(change.changeNo());

        service.processRefund(changes.findByChangeNo(change.changeNo()).orElseThrow());

        TicketChange refunded = changes.findByChangeNo(change.changeNo()).orElseThrow();
        assertThat(refunded.status()).isEqualTo(TicketChange.STATUS_SUCCESS);
        assertThat(refunded.refundStatus()).isEqualTo(TicketChange.REFUND_STATUS_SUCCESS);
        Order order = orders.findByOrderNumber(ORDER_NUMBER).orElseThrow();
        assertThat(order.getChangeRefundAmount()).isEqualByComparingTo("600.00");
        assertThat(order.netPaidAmount()).isEqualByComparingTo("680.00");
        assertThat(order.getStatus()).isEqualTo(OrderStatus.PAID);
        assertThat(order.getRefundedTicketCount()).isZero();
        assertThat(ledgers.all()).hasSize(1);
        OrderRefundLedger ledger = ledgers.all().getFirst();
        assertThat(ledger.ledgerType()).isEqualTo(OrderRefundLedger.TYPE_CHANGE_REFUND);
        assertThat(ledger.ticketRefundNo()).isEqualTo(change.refundRequestNo());
        assertThat(ledger.refundAmount()).isEqualByComparingTo("600.00");
        assertThat(payClient.refundCommands).hasSize(2);
        service.processRefund(refunded);
        assertThat(payClient.refundCommands).hasSize(2);
        assertThat(ledgers.all()).hasSize(1);
    }

    @Test
    @DisplayName("退差渠道明确失败记录失败原因且不自动重复退款")
    void refundExplicitFailureIsTerminal() {
        configureTicket(new BigDecimal("1280.00"), 2002L, "内场票 1280", Ticket.STATUS_VALID, 0);
        payClient.enqueueRefundFailure(new BigDecimal("600.00"), "渠道拒绝退款");

        TicketChange change = service.requestChange(TICKET_CODE, USER_ID, 3002L, 2011L, null, null);

        assertThat(change.status()).isEqualTo(TicketChange.STATUS_SUCCESS);
        assertThat(change.refundStatus()).isEqualTo(TicketChange.REFUND_STATUS_FAILED);
        assertThat(change.refundFailReason()).contains("渠道拒绝退款");
        assertThat(payClient.refundCommands).hasSize(1);
        assertThat(ledgers.all()).isEmpty();
        service.processRefund(change);
        assertThat(payClient.refundCommands).hasSize(1);
        assertThat(ledgers.all()).isEmpty();
    }

    @Test
    @DisplayName("补款超时自动撤销并恢复原票，迟到支付成功后独立退款且不写订单补款/退差台账")
    void timeoutCancelsAndLatePaymentRefundsSeparately() {
        TicketChange pending = service.requestChange(TICKET_CODE, USER_ID, 3002L, 2012L, null, "MOCK");
        changes.setPayExpireAt(pending.changeNo(), LocalDateTime.now().minusSeconds(1));
        service.pollPendingPay(changes.findByChangeNo(pending.changeNo()).orElseThrow());

        TicketChange cancelled = changes.findByChangeNo(pending.changeNo()).orElseThrow();
        assertThat(cancelled.status()).isEqualTo(TicketChange.STATUS_FAILED);
        assertThat(cancelled.failReason()).contains("超时");
        Ticket ticket = tickets.findByTicketCode(TICKET_CODE).orElseThrow();
        assertThat(ticket.status()).isEqualTo(Ticket.STATUS_VALID);
        assertThat(ticket.showTimeId()).isEqualTo(3001L);
        assertThat(ticket.categoryId()).isEqualTo(2001L);
        assertThat(ticket.price()).isEqualByComparingTo("680.00");
        assertThat(ticket.changeCount()).isZero();
        assertThat(programClient.releaseRequests).anySatisfy(request -> {
            assertThat(request.operationId()).isEqualTo("CHDR-" + pending.changeNo());
            assertThat(request.categoryId()).isEqualTo(2012L);
            assertThat(request.showTimeId()).isEqualTo(3002L);
        });
        assertThat(orders.findByOrderNumber(ORDER_NUMBER).orElseThrow().getChangeSupplementAmount())
                .isEqualByComparingTo("0.00");

        payClient.markPaid(pending.payBillNo());
        payClient.enqueueRefundError(new IllegalStateException("支付服务暂不可用"));
        service.processRefund(changes.findByChangeNo(pending.changeNo()).orElseThrow());
        TicketChange lateProcessing = changes.findByChangeNo(pending.changeNo()).orElseThrow();
        assertThat(lateProcessing.status()).isEqualTo(TicketChange.STATUS_FAILED);
        assertThat(lateProcessing.refundStatus()).isEqualTo(TicketChange.REFUND_STATUS_PROCESSING);
        assertThat(lateProcessing.refundPurpose()).isEqualTo(TicketChange.REFUND_PURPOSE_LATE_PAYMENT);
        assertThat(payClient.refundCommands).hasSize(1);
        RefundCommand lateCommand = payClient.refundCommands.getFirst();
        assertThat(lateCommand.amount()).isEqualByComparingTo("600.00");
        assertThat(lateCommand.bizType()).isEqualTo("LATE_PAYMENT");
        assertThat(lateCommand.bizNo()).isEqualTo(pending.changeNo());

        service.processRefund(lateProcessing);

        TicketChange lateRefunded = changes.findByChangeNo(pending.changeNo()).orElseThrow();
        assertThat(lateRefunded.status()).isEqualTo(TicketChange.STATUS_FAILED);
        assertThat(lateRefunded.refundStatus()).isEqualTo(TicketChange.REFUND_STATUS_SUCCESS);
        assertThat(payClient.refundCommands).hasSize(2);
        assertThat(ledgers.all()).isEmpty();
        Order order = orders.findByOrderNumber(ORDER_NUMBER).orElseThrow();
        assertThat(order.getChangeSupplementAmount()).isEqualByComparingTo("0.00");
        assertThat(order.getChangeRefundAmount()).isEqualByComparingTo("0.00");
        assertThat(order.netPaidAmount()).isEqualByComparingTo("680.00");
        assertThat(order.getStatus()).isEqualTo(OrderStatus.PAID);
        assertThat(tickets.findByTicketCode(TICKET_CODE).orElseThrow().showTimeId()).isEqualTo(3001L);
    }

    @Test
    @DisplayName("拒绝同场次同票档无变化改签，退款中的票不能改签，改签中的票不能退票")
    void rejectsNoChangeAndEnforcesRefundChangeMutex() {
        assertThatThrownBy(() -> service.requestChange(TICKET_CODE, USER_ID, 3001L, 2001L, null, null))
                .isInstanceOfSatisfying(BusinessException.class,
                        error -> assertThat(error.getCode()).isEqualTo(ResultCode.TICKET_CHANGE_NOT_ALLOWED.getCode()));

        configureTicket(new BigDecimal("680.00"), 2001L, "看台票 680", Ticket.STATUS_REFUNDING, 0);
        assertThatThrownBy(() -> service.requestChange(TICKET_CODE, USER_ID, 3002L, 2011L, null, null))
                .isInstanceOfSatisfying(BusinessException.class,
                        error -> assertThat(error.getCode()).isEqualTo(ResultCode.TICKET_CHANGE_NOT_ALLOWED.getCode()));

        configureTicket(new BigDecimal("680.00"), 2001L, "看台票 680", Ticket.STATUS_CHANGING, 0);
        TicketRefundService ticketRefundService = new TicketRefundService(tickets, null, null, null, null, null);
        assertThatThrownBy(() -> ticketRefundService.requestRefund(TICKET_CODE, USER_ID))
                .isInstanceOfSatisfying(BusinessException.class,
                        error -> assertThat(error.getCode()).isEqualTo(ResultCode.TICKET_REFUND_NOT_ALLOWED.getCode()));
    }

    private void configureTicket(BigDecimal price, Long categoryId, String categoryName, int status,
                                 int changeCount) {
        Ticket ticket = new Ticket(TICKET_ID, TICKET_CODE, ORDER_NUMBER, TICKET_USER_ID, USER_ID, PROGRAM_ID,
                3001L, categoryId, categoryName, "节目", "场馆", now.plusDays(10), null, "未指定座位", price,
                "甲", 1, "0001", "HASH21", status, changeCount, now, null, null);
        tickets.replace(ticket);
        Order order = new Order();
        order.setOrderNumber(ORDER_NUMBER);
        order.setUserId(USER_ID);
        order.setStatus(OrderStatus.PAID);
        order.setTotalAmount(price);
        order.setPayTime(now.minusMinutes(10));
        order.getTickets().add(new OrderTicketUser(TICKET_USER_ID, "甲", "123456789", "", ""));
        orders.save(order);
    }

    private static final class FakeTicketRepository implements TicketRepository {

        private final Map<String, Ticket> tickets = new LinkedHashMap<>();

        private void replace(Ticket ticket) {
            tickets.put(ticket.ticketCode(), ticket);
        }

        @Override
        public List<Ticket> findByOrderNumber(String orderNumber) {
            return tickets.values().stream().filter(ticket -> orderNumber.equals(ticket.orderNumber())).toList();
        }

        @Override
        public boolean existsByOrderNumber(String orderNumber) {
            return !findByOrderNumber(orderNumber).isEmpty();
        }

        @Override
        public Optional<Ticket> findByTicketCode(String ticketCode) {
            return Optional.ofNullable(tickets.get(ticketCode));
        }

        @Override
        public void insert(Ticket ticket) {
            tickets.put(ticket.ticketCode(), ticket);
        }

        @Override
        public com.ticket.common.core.api.PageResult<Ticket> pageByUser(Long userId, Integer status,
                                                                       int page, int size) {
            throw new UnsupportedOperationException();
        }

        @Override
        public boolean freezeForRefund(Long ticketId) {
            throw new UnsupportedOperationException();
        }

        @Override
        public boolean markRefunded(Long ticketId, LocalDateTime refundedAt) {
            throw new UnsupportedOperationException();
        }

        @Override
        public boolean unfreezeRefund(Long ticketId) {
            throw new UnsupportedOperationException();
        }

        @Override
        public boolean beginChange(Long ticketId) {
            Optional<Ticket> found = findById(ticketId);
            if (found.isEmpty() || found.get().status() != Ticket.STATUS_VALID
                    || (found.get().changeCount() != null && found.get().changeCount() != 0)) {
                return false;
            }
            replace(withStatus(found.get(), Ticket.STATUS_CHANGING));
            return true;
        }

        @Override
        public boolean revertChange(Long ticketId) {
            Optional<Ticket> found = findById(ticketId);
            if (found.isEmpty() || found.get().status() != Ticket.STATUS_CHANGING) {
                return false;
            }
            replace(withStatus(found.get(), Ticket.STATUS_VALID));
            return true;
        }

        @Override
        public boolean completeChange(Ticket changedTicket) {
            Optional<Ticket> found = findById(changedTicket.id());
            if (found.isEmpty() || found.get().status() != Ticket.STATUS_CHANGING) {
                return false;
            }
            replace(changedTicket);
            return true;
        }

        @Override
        public boolean markUsed(Long ticketId, LocalDateTime usedAt) {
            throw new UnsupportedOperationException();
        }

        @Override
        public boolean revokeUsed(Long ticketId) {
            throw new UnsupportedOperationException();
        }

        private Optional<Ticket> findById(Long id) {
            return tickets.values().stream().filter(ticket -> ticket.id().equals(id)).findFirst();
        }

        private Ticket withStatus(Ticket ticket, int status) {
            return new Ticket(ticket.id(), ticket.ticketCode(), ticket.orderNumber(), ticket.ticketUserId(),
                    ticket.userId(), ticket.programId(), ticket.showTimeId(), ticket.categoryId(),
                    ticket.categoryName(), ticket.programTitle(), ticket.venueName(), ticket.showTime(),
                    ticket.seatNo(), ticket.seatInfo(), ticket.price(), ticket.holderName(), ticket.idType(),
                    ticket.idLast4(), ticket.idHash(), status, ticket.changeCount(), ticket.issuedAt(),
                    ticket.usedAt(), ticket.refundedAt());
        }
    }

    private static final class FakeTicketChangeRepository implements TicketChangeRepository {

        private final Map<Long, TicketChange> changes = new LinkedHashMap<>();
        private long nextId = 1;

        private void setPayExpireAt(String changeNo, LocalDateTime expireAt) {
            TicketChange change = findByChangeNo(changeNo).orElseThrow();
            store(copy(change, change.status(), change.failReason(), change.retryCount(),
                    change.nextAttemptAt(), change.completedAt(), change.toSeatInfo(), change.payChannel(),
                    change.payBillNo(), expireAt, change.paidTime(), change.refundRequestNo(),
                    change.refundPurpose(), change.refundStatus(), change.refundFailReason()));
        }

        @Override
        public void insert(TicketChange change) {
            long id = change.id() == null ? nextId++ : change.id();
            store(copy(change, change.status(), change.failReason(), change.retryCount(),
                    change.nextAttemptAt(), change.completedAt(), change.toSeatInfo(), change.payChannel(),
                    change.payBillNo(), change.payExpireAt(), change.paidTime(), change.refundRequestNo(),
                    change.refundPurpose(), change.refundStatus(), change.refundFailReason(), id));
        }

        @Override
        public Optional<TicketChange> findByChangeNo(String changeNo) {
            return changes.values().stream().filter(change -> change.changeNo().equals(changeNo)).findFirst();
        }

        @Override
        public Optional<TicketChange> findLatestByTicketId(Long ticketId) {
            return changes.values().stream().filter(change -> change.ticketId().equals(ticketId))
                    .max((left, right) -> left.id().compareTo(right.id()));
        }

        @Override
        public List<TicketChange> findDue(LocalDateTime now, int limit) {
            return changes.values().stream()
                    .filter(change -> change.status() == TicketChange.STATUS_PROCESSING)
                    .filter(change -> change.nextAttemptAt() == null || !change.nextAttemptAt().isAfter(now))
                    .limit(limit).toList();
        }

        @Override
        public List<TicketChange> findPendingPay(LocalDateTime now, int limit) {
            return changes.values().stream()
                    .filter(change -> change.status() == TicketChange.STATUS_PENDING_PAY)
                    .filter(change -> change.nextAttemptAt() == null || !change.nextAttemptAt().isAfter(now))
                    .limit(limit).toList();
        }

        @Override
        public List<TicketChange> findRefundDue(LocalDateTime now, int limit) {
            return changes.values().stream()
                    .filter(change -> change.nextAttemptAt() == null || !change.nextAttemptAt().isAfter(now))
                    .filter(change -> change.refundStatus() == TicketChange.REFUND_STATUS_PROCESSING
                            || (change.refundStatus() == TicketChange.REFUND_STATUS_NONE
                            && ((change.status() == TicketChange.STATUS_SUCCESS
                            && change.priceDiff() != null && change.priceDiff().signum() < 0)
                            || (change.status() == TicketChange.STATUS_FAILED
                            && change.payBillNo() != null && !change.payBillNo().isBlank()))))
                    .limit(limit).toList();
        }

        @Override
        public int markSuccess(Long id, LocalDateTime completedAt) {
            TicketChange change = changes.get(id);
            if (change == null || change.status() != TicketChange.STATUS_PROCESSING) {
                return 0;
            }
            store(copy(change, TicketChange.STATUS_SUCCESS, "", change.retryCount(), completedAt, completedAt,
                    change.toSeatInfo(), change.payChannel(), change.payBillNo(), change.payExpireAt(),
                    change.paidTime(), change.refundRequestNo(), change.refundPurpose(), change.refundStatus(),
                    change.refundFailReason()));
            return 1;
        }

        @Override
        public int markFailed(Long id, String failReason, LocalDateTime completedAt) {
            TicketChange change = changes.get(id);
            if (change == null || change.status() != TicketChange.STATUS_PROCESSING) {
                return 0;
            }
            store(copy(change, TicketChange.STATUS_FAILED, failReason, change.retryCount(), completedAt,
                    completedAt, change.toSeatInfo(), change.payChannel(), change.payBillNo(),
                    change.payExpireAt(), change.paidTime(), change.refundRequestNo(), change.refundPurpose(),
                    change.refundStatus(), change.refundFailReason()));
            return 1;
        }

        @Override
        public int markRetry(Long id, int retryCount, LocalDateTime nextAttemptAt, String failReason) {
            TicketChange change = changes.get(id);
            if (change == null || change.status() != TicketChange.STATUS_PROCESSING) {
                return 0;
            }
            store(copy(change, change.status(), failReason, retryCount, nextAttemptAt, change.completedAt(),
                    change.toSeatInfo(), change.payChannel(), change.payBillNo(), change.payExpireAt(),
                    change.paidTime(), change.refundRequestNo(), change.refundPurpose(), change.refundStatus(),
                    change.refundFailReason()));
            return 1;
        }

        @Override
        public int updateToSeatInfo(Long id, String toSeatInfo) {
            TicketChange change = changes.get(id);
            if (change == null) {
                return 0;
            }
            store(copy(change, change.status(), change.failReason(), change.retryCount(), change.nextAttemptAt(),
                    change.completedAt(), toSeatInfo, change.payChannel(), change.payBillNo(),
                    change.payExpireAt(), change.paidTime(), change.refundRequestNo(), change.refundPurpose(),
                    change.refundStatus(), change.refundFailReason()));
            return 1;
        }

        @Override
        public int markPendingPay(Long id, String payChannel, String payBillNo, LocalDateTime payExpireAt,
                                  LocalDateTime nextAttemptAt) {
            TicketChange change = changes.get(id);
            if (change == null || change.status() != TicketChange.STATUS_PROCESSING) {
                return 0;
            }
            store(copy(change, TicketChange.STATUS_PENDING_PAY, "", change.retryCount(), nextAttemptAt,
                    change.completedAt(), change.toSeatInfo(), payChannel, payBillNo, payExpireAt,
                    change.paidTime(), change.refundRequestNo(), change.refundPurpose(), change.refundStatus(),
                    change.refundFailReason()));
            return 1;
        }

        @Override
        public int markPaid(Long id, LocalDateTime paidTime, LocalDateTime nextAttemptAt) {
            TicketChange change = changes.get(id);
            if (change == null || change.status() != TicketChange.STATUS_PENDING_PAY) {
                return 0;
            }
            store(copy(change, TicketChange.STATUS_PROCESSING, "", change.retryCount(), nextAttemptAt,
                    change.completedAt(), change.toSeatInfo(), change.payChannel(), change.payBillNo(),
                    change.payExpireAt(), paidTime, change.refundRequestNo(), change.refundPurpose(),
                    change.refundStatus(), change.refundFailReason()));
            return 1;
        }

        @Override
        public int markPendingRetry(Long id, int retryCount, LocalDateTime nextAttemptAt, String failReason) {
            TicketChange change = changes.get(id);
            if (change == null || change.status() != TicketChange.STATUS_PENDING_PAY) {
                return 0;
            }
            store(copy(change, change.status(), failReason, retryCount, nextAttemptAt, change.completedAt(),
                    change.toSeatInfo(), change.payChannel(), change.payBillNo(), change.payExpireAt(),
                    change.paidTime(), change.refundRequestNo(), change.refundPurpose(), change.refundStatus(),
                    change.refundFailReason()));
            return 1;
        }

        @Override
        public int markFailedFromPending(Long id, String failReason, LocalDateTime completedAt) {
            TicketChange change = changes.get(id);
            if (change == null || change.status() != TicketChange.STATUS_PENDING_PAY) {
                return 0;
            }
            store(copy(change, TicketChange.STATUS_FAILED, failReason, change.retryCount(), completedAt,
                    completedAt, change.toSeatInfo(), change.payChannel(), change.payBillNo(),
                    change.payExpireAt(), change.paidTime(), change.refundRequestNo(), change.refundPurpose(),
                    change.refundStatus(), change.refundFailReason()));
            return 1;
        }

        @Override
        public int markRefundInitiated(Long id, String refundRequestNo, String refundPurpose,
                                       LocalDateTime nextAttemptAt) {
            TicketChange change = changes.get(id);
            if (change == null || change.refundStatus() != TicketChange.REFUND_STATUS_NONE) {
                return 0;
            }
            store(copy(change, change.status(), change.failReason(), change.retryCount(), nextAttemptAt,
                    change.completedAt(), change.toSeatInfo(), change.payChannel(), change.payBillNo(),
                    change.payExpireAt(), change.paidTime(), refundRequestNo, refundPurpose,
                    TicketChange.REFUND_STATUS_PROCESSING, ""));
            return 1;
        }

        @Override
        public int markRefundSuccess(Long id) {
            TicketChange change = changes.get(id);
            if (change == null || change.refundStatus() != TicketChange.REFUND_STATUS_PROCESSING) {
                return 0;
            }
            store(copy(change, change.status(), "", change.retryCount(), change.nextAttemptAt(),
                    change.completedAt(), change.toSeatInfo(), change.payChannel(), change.payBillNo(),
                    change.payExpireAt(), change.paidTime(), change.refundRequestNo(), change.refundPurpose(),
                    TicketChange.REFUND_STATUS_SUCCESS, ""));
            return 1;
        }

        @Override
        public int markRefundFailed(Long id, String failReason) {
            TicketChange change = changes.get(id);
            if (change == null || change.refundStatus() != TicketChange.REFUND_STATUS_PROCESSING) {
                return 0;
            }
            store(copy(change, change.status(), change.failReason(), change.retryCount(),
                    change.nextAttemptAt(), change.completedAt(), change.toSeatInfo(), change.payChannel(),
                    change.payBillNo(), change.payExpireAt(), change.paidTime(), change.refundRequestNo(),
                    change.refundPurpose(), TicketChange.REFUND_STATUS_FAILED, failReason));
            return 1;
        }

        @Override
        public int markRefundRetry(Long id, int retryCount, LocalDateTime nextAttemptAt, String failReason) {
            TicketChange change = changes.get(id);
            if (change == null || change.refundStatus() != TicketChange.REFUND_STATUS_PROCESSING) {
                return 0;
            }
            store(copy(change, change.status(), failReason, retryCount, nextAttemptAt, change.completedAt(),
                    change.toSeatInfo(), change.payChannel(), change.payBillNo(), change.payExpireAt(),
                    change.paidTime(), change.refundRequestNo(), change.refundPurpose(), change.refundStatus(),
                    change.refundFailReason()));
            return 1;
        }

        @Override
        public int scheduleLateCheck(Long id, int retryCount, LocalDateTime nextAttemptAt) {
            TicketChange change = changes.get(id);
            if (change == null || change.status() != TicketChange.STATUS_FAILED
                    || change.refundStatus() != TicketChange.REFUND_STATUS_NONE) {
                return 0;
            }
            store(copy(change, change.status(), change.failReason(), retryCount, nextAttemptAt,
                    change.completedAt(), change.toSeatInfo(), change.payChannel(), change.payBillNo(),
                    change.payExpireAt(), change.paidTime(), change.refundRequestNo(), change.refundPurpose(),
                    change.refundStatus(), change.refundFailReason()));
            return 1;
        }

        private void store(TicketChange change) {
            changes.put(change.id(), change);
        }

        private TicketChange copy(TicketChange o, Integer status, String failReason, Integer retryCount,
                                  LocalDateTime nextAttemptAt, LocalDateTime completedAt, String toSeatInfo,
                                  String payChannel, String payBillNo, LocalDateTime payExpireAt,
                                  LocalDateTime paidTime, String refundRequestNo, String refundPurpose,
                                  Integer refundStatus, String refundFailReason, Long... idOverride) {
            Long id = idOverride.length > 0 ? idOverride[0] : o.id();
            return new TicketChange(id, o.changeNo(), o.ticketId(), o.ticketCode(), o.orderNumber(), o.userId(),
                    o.programId(), o.fromShowTimeId(), o.toShowTimeId(), o.fromCategoryId(), o.toCategoryId(),
                    o.fromCategoryName(), o.toCategoryName(), o.fromShowTime(), o.toShowTime(), o.fromSeatNo(),
                    o.toSeatNo(), o.fromSeatInfo(), toSeatInfo, status, failReason, retryCount, nextAttemptAt,
                    completedAt, o.createTime(), o.fromPrice(), o.toPrice(), o.priceDiff(), payChannel,
                    payBillNo, payExpireAt, paidTime, refundRequestNo, refundPurpose, refundStatus,
                    refundFailReason);
        }
    }

    private static final class FakeQuotaRepository implements QuotaRepository {

        private final List<QuotaHolder> holders = new ArrayList<>();
        private final Map<String, Integer> accountUsage = new HashMap<>();
        private final Map<String, Integer> identityUsage = new HashMap<>();
        private long nextId = 100;

        private void addConfirmed(String orderNumber, Long ticketUserId, Long userId, Long showTimeId,
                                  String idHash) {
            holders.add(new QuotaHolder(nextId++, orderNumber, ticketUserId, userId, PROGRAM_ID, showTimeId,
                    "甲", 1, "0001", idHash, QuotaHolder.STATE_CONFIRMED, null));
            accountUsage.merge(accountKey(showTimeId, userId), 1, Integer::sum);
            identityUsage.merge(identityKey(showTimeId, idHash), 1, Integer::sum);
        }

        private QuotaHolder holder(String orderNumber, Long ticketUserId) {
            return holders.stream().filter(holder -> holder.orderNumber().equals(orderNumber)
                    && holder.ticketUserId().equals(ticketUserId)).findFirst().orElseThrow();
        }

        private String accountKey(Long showTimeId, Long userId) {
            return showTimeId + ":" + userId;
        }

        private String identityKey(Long showTimeId, String idHash) {
            return showTimeId + ":" + idHash;
        }

        @Override
        public List<QuotaHolder> findByOrderNumber(String orderNumber) {
            return holders.stream().filter(holder -> holder.orderNumber().equals(orderNumber)).toList();
        }

        @Override
        public void insertHolder(QuotaHolder holder) {
            holders.add(holder);
        }

        @Override
        public boolean increaseAccountUsage(Long showTimeId, Long userId, int quantity, int limit) {
            String key = accountKey(showTimeId, userId);
            int current = accountUsage.getOrDefault(key, 0);
            if (current + quantity > limit) {
                return false;
            }
            accountUsage.put(key, current + quantity);
            return true;
        }

        @Override
        public void decreaseAccountUsage(Long showTimeId, Long userId, int quantity) {
            String key = accountKey(showTimeId, userId);
            accountUsage.put(key, Math.max(0, accountUsage.getOrDefault(key, 0) - quantity));
        }

        @Override
        public boolean increaseIdentityUsage(Long showTimeId, String idHash, int quantity, int limit) {
            String key = identityKey(showTimeId, idHash);
            int current = identityUsage.getOrDefault(key, 0);
            if (current + quantity > limit) {
                return false;
            }
            identityUsage.put(key, current + quantity);
            return true;
        }

        @Override
        public void decreaseIdentityUsage(Long showTimeId, String idHash, int quantity) {
            String key = identityKey(showTimeId, idHash);
            identityUsage.put(key, Math.max(0, identityUsage.getOrDefault(key, 0) - quantity));
        }

        @Override
        public boolean transitionState(Long holderId, int fromState, int toState) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void forceConfirmed(Long holderId) {
            throw new UnsupportedOperationException();
        }

        @Override
        public int countDistinctUsersByIdHashSince(String idHash, Long currentUserId, LocalDateTime since) {
            throw new UnsupportedOperationException();
        }

        @Override
        public List<String> findExpiredHeldOrderNumbers(LocalDateTime now, int limit) {
            return List.of();
        }

        @Override
        public int accountUsage(Long showTimeId, Long userId) {
            return accountUsage.getOrDefault(accountKey(showTimeId, userId), 0);
        }

        @Override
        public int identityUsage(Long showTimeId, String idHash) {
            return identityUsage.getOrDefault(identityKey(showTimeId, idHash), 0);
        }

        @Override
        public boolean migrateHolderShowTime(Long holderId, Long fromShowTimeId, Long toShowTimeId) {
            for (int index = 0; index < holders.size(); index++) {
                QuotaHolder holder = holders.get(index);
                if (holder.id().equals(holderId) && holder.showTimeId().equals(fromShowTimeId)) {
                    holders.set(index, new QuotaHolder(holder.id(), holder.orderNumber(),
                            holder.ticketUserId(), holder.userId(), holder.programId(), toShowTimeId,
                            holder.holderName(), holder.idType(), holder.idLast4(), holder.idHash(),
                            holder.state(), holder.expireAt()));
                    return true;
                }
            }
            return false;
        }
    }

    private static final class FakeProgramClient implements ProgramClient {

        private List<ShowTimeDTO> shows = List.of();
        private List<TicketCategoryDTO> categories = List.of();
        private final List<TicketStockDeductRequest> deductRequests = new ArrayList<>();
        private final List<TicketStockReleaseRequest> releaseRequests = new ArrayList<>();

        private void configure(List<ShowTimeDTO> shows, List<TicketCategoryDTO> categories) {
            this.shows = List.copyOf(shows);
            this.categories = List.copyOf(categories);
        }

        @Override
        public Result<ProgramDTO> getProgram(Long id) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Result<List<TicketCategoryDTO>> listCategories(Long id) {
            return Result.ok(categories);
        }

        @Override
        public Result<List<ShowTimeDTO>> listShowTimes(Long id) {
            return Result.ok(shows);
        }

        @Override
        public Result<StockDeductResult> deductStock(StockDeductRequest request) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Result<Void> releaseStock(StockReleaseRequest request) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Result<StockDeductResult> deductTicketStock(TicketStockDeductRequest request) {
            deductRequests.add(request);
            TicketCategoryDTO category = categories.stream()
                    .filter(item -> item.id().equals(request.categoryId())).findFirst().orElse(null);
            ShowTimeDTO show = shows.stream()
                    .filter(item -> item.id().equals(request.showTimeId())).findFirst().orElse(null);
            return Result.ok(new StockDeductResult(request.orderNumber(), request.categoryId(),
                    category == null ? BigDecimal.ZERO : category.price(),
                    category == null ? BigDecimal.ZERO : category.price(), 99, List.of(), SeatMode.NONE,
                    request.showTimeId(), show == null ? null : show.showTime(),
                    category == null ? "" : category.name()));
        }

        @Override
        public Result<Void> releaseTicketStock(TicketStockReleaseRequest request) {
            releaseRequests.add(request);
            return Result.ok();
        }

        @Override
        public Result<Void> confirmSeats(SeatConfirmRequest request) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Result<List<ProgramDTO>> searchPrograms(Long cityId, String keyword, Integer page, Integer size) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Result<List<StockLogDTO>> listUnreleased(String through, String afterTime, long afterId) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Result<List<StockLogDTO>> listStockLogs(String orderNumber) {
            throw new UnsupportedOperationException();
        }
    }

    private static final class FakePayClient implements PayClient {

        private final Map<String, PayBillDTO> bills = new LinkedHashMap<>();
        private final List<ChangePayCreateCommand> changePaymentCommands = new ArrayList<>();
        private final List<RefundCommand> refundCommands = new ArrayList<>();
        private final Deque<Object> refundResponses = new ArrayDeque<>();
        private long nextBillId = 500;

        private void markPaid(String outOrderNo) {
            PayBillDTO bill = bills.get(outOrderNo);
            if (bill == null) {
                throw new IllegalStateException("改签支付单不存在 " + outOrderNo);
            }
            bills.put(outOrderNo, new PayBillDTO(bill.id(), bill.outOrderNo(), bill.orderNumber(), bill.userId(),
                    bill.amount(), bill.channel(), PayStatus.PAID.getCode(), "MOCK-" + outOrderNo,
                    LocalDateTime.now(), bill.createTime(), ""));
        }

        private void enqueueRefundError(RuntimeException error) {
            refundResponses.add(error);
        }

        private void enqueueRefundFailure(BigDecimal amount, String reason) {
            refundResponses.add(refundBill(amount, RefundBillDTO.STATUS_FAILED, reason, BigDecimal.ZERO));
        }

        @Override
        public Result<PayBillDTO> createPayment(PayCreateCommand command) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Result<PayBillDTO> getByOrderNumber(String orderNumber) {
            return Result.ok(null);
        }

        @Override
        public Result<PayBillDTO> createChangePayment(ChangePayCreateCommand command) {
            changePaymentCommands.add(command);
            String gene = command.orderNumber().length() <= 4 ? command.orderNumber()
                    : command.orderNumber().substring(command.orderNumber().length() - 4);
            String outOrderNo = "PC" + command.changeNo() + "-" + gene;
            PayBillDTO existing = bills.get(outOrderNo);
            if (existing != null) {
                return Result.ok(existing);
            }
            String channel = command.channel() == null || command.channel().isBlank()
                    ? "MOCK" : command.channel().toUpperCase();
            PayBillDTO bill = new PayBillDTO(nextBillId++, outOrderNo, command.orderNumber(), command.userId(),
                    command.amount(), channel, PayStatus.NO_PAY.getCode(), null, null, LocalDateTime.now(),
                    "mock://pay/" + outOrderNo);
            bills.put(outOrderNo, bill);
            return Result.ok(bill);
        }

        @Override
        public Result<PayBillDTO> getByOutOrderNo(String outOrderNo) {
            return Result.ok(bills.get(outOrderNo));
        }

        @Override
        public Result<RefundBillDTO> refund(RefundCommand command) {
            refundCommands.add(command);
            Object response = refundResponses.poll();
            if (response instanceof RuntimeException error) {
                throw error;
            }
            if (response instanceof RefundBillDTO bill) {
                return Result.ok(bill);
            }
            return Result.ok(refundBill(command.amount(), RefundBillDTO.STATUS_SUCCESS, "", command.amount()));
        }

        @Override
        public Result<RefundBillDTO> getRefundByRequestNo(String refundRequestNo) {
            return Result.ok(null);
        }

        @Override
        public Result<PayBillDTO> getBillByOrderNumber(String orderNumber) {
            return Result.ok(null);
        }

        @Override
        public Result<RefundBillDTO> getRefundBillByOrderNumber(String orderNumber) {
            return Result.ok(null);
        }

        private RefundBillDTO refundBill(BigDecimal amount, int status, String failReason,
                                         BigDecimal successAmount) {
            return new RefundBillDTO(nextBillId++, null, null, amount, status, LocalDateTime.now(), false,
                    null, null, null, failReason, successAmount, false);
        }
    }

    private static final class FakeOrderRepository implements OrderRepository {

        private final Map<String, Order> orders = new LinkedHashMap<>();

        @Override
        public void save(Order order) {
            orders.put(order.getOrderNumber(), order);
        }

        @Override
        public Optional<Order> findByOrderNumber(String orderNumber) {
            return Optional.ofNullable(orders.get(orderNumber));
        }

        @Override
        public Optional<Order> lockByOrderNumber(String orderNumber) {
            return findByOrderNumber(orderNumber);
        }

        @Override
        public boolean applyChangeSupplement(String orderNumber, BigDecimal amount) {
            Order order = orders.get(orderNumber);
            if (order == null) {
                return false;
            }
            order.setChangeSupplementAmount(order.getChangeSupplementAmount().add(amount));
            return true;
        }

        @Override
        public boolean applyChangeRefund(String orderNumber, BigDecimal amount) {
            Order order = orders.get(orderNumber);
            if (order == null) {
                return false;
            }
            order.setChangeRefundAmount(order.getChangeRefundAmount().add(amount));
            return true;
        }

        @Override
        public boolean applyRefund(String orderNumber, int expectedStatus, int newStatus,
                                   BigDecimal amount, int ticketCount) {
            throw new UnsupportedOperationException();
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

        private List<OrderRefundLedger> all() {
            return ledgers;
        }
    }

    private static final class FakeOutboxRepository implements NotificationOutboxRepository {

        private final List<NotificationOutboxEvent> events = new ArrayList<>();

        @Override
        public void insert(NotificationOutboxEvent event) {
            events.add(event);
        }

        @Override
        public boolean existsByEventId(String eventId) {
            return events.stream().anyMatch(event -> event.eventId().equals(eventId));
        }

        @Override
        public List<NotificationOutboxEvent> findDue(LocalDateTime now, int limit) {
            throw new UnsupportedOperationException();
        }

        @Override
        public boolean claim(Long id, String token, LocalDateTime now, LocalDateTime claimUntil) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void markSent(Long id, String token, LocalDateTime sentAt) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void markRetry(Long id, String token, LocalDateTime nextRetryAt, String lastError) {
            throw new UnsupportedOperationException();
        }

        @Override
        public long countPending() {
            return 0;
        }

        @Override
        public LocalDateTime findOldestPendingCreateTime() {
            return null;
        }

        @Override
        public long countSentBefore(LocalDateTime cutoff) {
            return 0;
        }

        @Override
        public long deleteSentBefore(LocalDateTime cutoff) {
            return 0;
        }
    }
}
