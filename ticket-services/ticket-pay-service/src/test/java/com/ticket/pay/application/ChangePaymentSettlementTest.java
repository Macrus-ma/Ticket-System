package com.ticket.pay.application;

import com.ticket.api.pay.dto.ChangePayCreateCommand;
import com.ticket.api.pay.dto.RefundBillDTO;
import com.ticket.api.pay.dto.RefundCommand;
import com.ticket.api.pay.enums.PayStatus;
import com.ticket.common.core.api.Result;
import com.ticket.common.core.api.ResultCode;
import com.ticket.common.core.exception.BusinessException;
import com.ticket.pay.application.support.PaymentChannelRegistry;
import com.ticket.pay.domain.channel.PayCallbackRequest;
import com.ticket.pay.domain.channel.PayCreateResult;
import com.ticket.pay.domain.channel.PaymentChannel;
import com.ticket.pay.domain.channel.PaymentQueryResult;
import com.ticket.pay.domain.channel.RefundQueryResult;
import com.ticket.pay.domain.channel.RefundResult;
import com.ticket.pay.domain.model.PayBill;
import com.ticket.pay.domain.model.RefundBill;
import com.ticket.pay.domain.repository.PayBillRepository;
import com.ticket.pay.domain.repository.RefundBillRepository;
import com.ticket.pay.infrastructure.config.AlipayProperties;
import com.ticket.pay.infrastructure.persistence.mapper.PayOrderNotificationMapper;
import com.ticket.pay.infrastructure.persistence.mapper.RefundBillMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ChangePaymentSettlementTest {

    private FakePayBillRepository payments;
    private FakeRefundBillRepository refunds;
    private FakeChannel mockChannel;
    private FakeChannel alipayChannel;
    private PaymentChannelRegistry channels;
    private FakeNotificationMapper notificationMapper;
    private RefundPersistenceService persistence;
    private RefundServiceImpl refundService;
    private PayOrderNotificationService notifications;

    @BeforeEach
    void setUp() {
        payments = new FakePayBillRepository();
        refunds = new FakeRefundBillRepository();
        mockChannel = new FakeChannel("MOCK", payments);
        alipayChannel = new FakeChannel("ALIPAY", payments);
        channels = new PaymentChannelRegistry(List.of(mockChannel, alipayChannel), "MOCK");
        notificationMapper = new FakeNotificationMapper();
        RefundBillMapper mapper = refundMapperProxy();
        persistence = new RefundPersistenceService(payments, refunds, notificationMapper, mapper, null);
        refundService = new RefundServiceImpl(payments, refunds, mapper, persistence, channels);
        notifications = new PayOrderNotificationService(notificationMapper, payments, null, null, persistence, null);
    }

    @Test
    @DisplayName("跨多张已支付支付单的退款拆分为聚合父请求与子退款单，已成功子单不重发且累计不超实付")
    void splitsRefundAcrossPaidBillsAndAggregatesStatus() {
        String orderNumber = "ORDER0001";
        String gene = orderNumber.substring(orderNumber.length() - 4);
        addOrderBill(orderNumber, "100.00", "MOCK");
        addChangeBill("CHG1", orderNumber, "PCCHG1-" + gene, "100.00", "MOCK");
        String requestNo = "TRTEST-" + gene;

        RefundBill result = refundService.refund(new RefundCommand(orderNumber, new BigDecimal("150.00"),
                "按票退款", requestNo, "TICKET_REFUND", requestNo));

        assertThat(result.isAggregate()).isTrue();
        assertThat(result.getOutOrderNo()).isEqualTo(requestNo);
        assertThat(result.getStatus()).isEqualTo(RefundBill.STATUS_SUCCESS);
        assertThat(result.getSuccessAmount()).isEqualByComparingTo("150.00");
        RefundBill parent = refunds.findByOutOrderNo(requestNo).orElseThrow();
        assertThat(parent.isAggregate()).isTrue();
        assertThat(parent.getPayBillId()).isNull();
        List<RefundBill> children = refunds.listByOrderNumber(orderNumber).stream().
                filter(child -> requestNo.equals(child.getParentRefundRequestNo())).toList();
        assertThat(children).hasSize(2);
        assertThat(children).allSatisfy(child -> {
            assertThat(child.getOutOrderNo()).startsWith("CR").endsWith(gene);
            assertThat(child.getStatus()).isEqualTo(RefundBill.STATUS_SUCCESS);
            assertThat(child.getChannel()).isEqualTo("MOCK");
        });
        assertThat(children.stream().map(RefundBill::getAmount).reduce(BigDecimal.ZERO, BigDecimal::add))
                .isEqualByComparingTo("150.00");
        assertThat(mockChannel.refundCalls).hasSize(2);
        Map<String, Integer> callsAfterFirst = new LinkedHashMap<>(mockChannel.refundCalls);

        RefundBill repeated = refundService.refund(new RefundCommand(orderNumber, new BigDecimal("150.00"),
                "按票退款", requestNo, "TICKET_REFUND", requestNo));
        assertThat(repeated.getStatus()).isEqualTo(RefundBill.STATUS_SUCCESS);
        assertThat(mockChannel.refundCalls).isEqualTo(callsAfterFirst);

        RefundBill second = refundService.refund(new RefundCommand(orderNumber, new BigDecimal("50.00"),
                "剩余退款", "TREXTRA-" + gene, "TICKET_REFUND", "TREXTRA-" + gene));
        assertThat(second.isAggregate()).isFalse();
        assertThat(second.getStatus()).isEqualTo(RefundBill.STATUS_SUCCESS);
        RefundBill single = refunds.findByOutOrderNo("TREXTRA-" + gene).orElseThrow();
        assertThat(single.getPayBillId()).isEqualTo(2L);
        assertThatThrownBy(() -> refundService.refund(new RefundCommand(orderNumber, new BigDecimal("1.00"),
                "超限退款", "TROVER-" + gene, "TICKET_REFUND", "TROVER-" + gene)))
                .isInstanceOfSatisfying(BusinessException.class,
                        error -> assertThat(error.getCode()).isEqualTo(ResultCode.REFUND_FAILED.getCode()));
        assertThat(refunds.findByOutOrderNo("TROVER-" + gene)).isEmpty();
    }

    @Test
    @DisplayName("聚合退款任一子单明确失败即失败并记录已成功金额与失败原因，且不重复重发")
    void aggregateFailureRecordsSuccessAmountAndDoesNotRetry() {
        String orderNumber = "ORDER0002";
        String gene = orderNumber.substring(orderNumber.length() - 4);
        addOrderBill(orderNumber, "100.00", "MOCK");
        addChangeBill("CHG2", orderNumber, "PCCHG2-" + gene, "100.00", "MOCK");
        mockChannel.failPayBillOutOrderNos.add("PCCHG2-" + gene);
        String requestNo = "TRFAIL-" + gene;

        RefundBill result = refundService.refund(new RefundCommand(orderNumber, new BigDecimal("150.00"),
                "按票退款", requestNo, "TICKET_REFUND", requestNo));

        assertThat(result.isAggregate()).isTrue();
        assertThat(result.getStatus()).isEqualTo(RefundBill.STATUS_FAILED);
        assertThat(result.getSuccessAmount()).isEqualByComparingTo("100.00");
        assertThat(result.getFailReason()).contains("失败");
        List<RefundBill> children = refunds.listByOrderNumber(orderNumber).stream().
                filter(child -> requestNo.equals(child.getParentRefundRequestNo())).toList();
        assertThat(children).extracting(RefundBill::getStatus)
                .containsExactlyInAnyOrder(RefundBill.STATUS_SUCCESS, RefundBill.STATUS_FAILED);
        Map<String, Integer> callsAfterFirst = new LinkedHashMap<>(mockChannel.refundCalls);
        assertThat(callsAfterFirst).hasSize(2);

        RefundBill repeated = refundService.refund(new RefundCommand(orderNumber, new BigDecimal("150.00"),
                "按票退款", requestNo, "TICKET_REFUND", requestNo));
        assertThat(repeated.getStatus()).isEqualTo(RefundBill.STATUS_FAILED);
        assertThat(mockChannel.refundCalls).isEqualTo(callsAfterFirst);
    }

    @Test
    @DisplayName("单张支付单可覆盖时保留原退款请求号与单退款单行为")
    void singleBillRefundKeepsLegacyShape() {
        String orderNumber = "ORDER0003";
        String gene = orderNumber.substring(orderNumber.length() - 4);
        addOrderBill(orderNumber, "100.00", "MOCK");
        String requestNo = "TRSINGLE-" + gene;

        RefundBill result = refundService.refund(new RefundCommand(orderNumber, new BigDecimal("30.00"),
                "按票退款", requestNo, "CHANGE_REFUND", "CHG3"));

        assertThat(result.isAggregate()).isFalse();
        assertThat(result.getOutOrderNo()).isEqualTo(requestNo);
        assertThat(result.getStatus()).isEqualTo(RefundBill.STATUS_SUCCESS);
        assertThat(refunds.listByOrderNumber(orderNumber)).hasSize(1);
        RefundBill row = refunds.findByOutOrderNo(requestNo).orElseThrow();
        assertThat(row.getPayBillId()).isEqualTo(1L);
        assertThat(row.getBizType()).isEqualTo("CHANGE_REFUND");
        assertThat(row.getBizNo()).isEqualTo("CHG3");
        assertThat(mockChannel.refundCalls).hasSize(1);

        refundService.refund(new RefundCommand(orderNumber, new BigDecimal("30.00"),
                "按票退款", requestNo, "CHANGE_REFUND", "CHG3"));
        assertThat(mockChannel.refundCalls).hasSize(1);
    }

    @Test
    @DisplayName("改签差价支付单使用订单基因支付单号且幂等，不影响原订单支付单查询")
    void createsChangeDiffPaymentIdempotently() {
        String orderNumber = "1001";
        payments.add(newBill(1L, "P" + orderNumber, orderNumber, "100.00", "MOCK", PayStatus.PAID,
                PayBill.BIZ_ORDER, orderNumber, LocalDateTime.now().minusMinutes(10)));
        PaymentServiceImpl paymentService = new PaymentServiceImpl(payments, channels, null);

        PayBill created = paymentService.createChangePayment(new ChangePayCreateCommand(orderNumber, "CHG10",
                7L, new BigDecimal("50.00"), null, "改签补差"));
        assertThat(created.getOutOrderNo()).isEqualTo("PCCHG10-1001");
        assertThat(created.getOutOrderNo()).endsWith("1001");
        assertThat(created.getBizType()).isEqualTo(PayBill.BIZ_CHANGE_DIFF);
        assertThat(created.getBizNo()).isEqualTo("CHG10");
        assertThat(created.getChannel()).isEqualTo("MOCK");
        assertThat(created.getStatus()).isEqualTo(PayStatus.NO_PAY);
        assertThat(paymentService.getByOrderNumber(orderNumber).getOutOrderNo()).isEqualTo("P1001");
        assertThat(paymentService.findByOutOrderNo("PCCHG10-1001")).isPresent();

        PayBill reused = paymentService.createChangePayment(new ChangePayCreateCommand(orderNumber, "CHG10",
                7L, new BigDecimal("50.00"), null, "改签补差"));
        assertThat(reused.getId()).isEqualTo(created.getId());
        assertThat(payments.bills).hasSize(2);
        assertThatThrownBy(() -> paymentService.createChangePayment(new ChangePayCreateCommand(orderNumber,
                "CHG10", 7L, new BigDecimal("50.00"), "ALIPAY", "改签补差")))
                .isInstanceOf(BusinessException.class);

        PayBill switched = paymentService.createChangePayment(new ChangePayCreateCommand(orderNumber, "CHG11",
                7L, new BigDecimal("20.00"), "ALIPAY", "改签补差"));
        assertThat(switched.getChannel()).isEqualTo("ALIPAY");
        assertThat(switched.getOutOrderNo()).isEqualTo("PCCHG11-1001");
    }

    @Test
    @DisplayName("改签差价支付回调只确认支付，不写入也不投递原订单 PAID 通知")
    void changePaymentCallbackDoesNotNotifyOrderPaid() {
        String orderNumber = "1002";
        String outOrderNo = "PCCHG12-1002";
        payments.add(newBill(1L, outOrderNo, orderNumber, "40.00", "MOCK", PayStatus.NO_PAY,
                PayBill.BIZ_CHANGE_DIFF, "CHG12", LocalDateTime.now()));
        PaymentCallbackServiceImpl callbackService = new PaymentCallbackServiceImpl(
                payments, channels, persistence, notifications);

        callbackService.handleMockCallback(new MockCallbackCommand(outOrderNo, "MOCK-CHG", new BigDecimal("40.00")));

        assertThat(payments.findByOutOrderNo(outOrderNo).orElseThrow().getStatus()).isEqualTo(PayStatus.PAID);
        assertThat(notificationMapper.enqueueCalls).isZero();
        assertThat(notificationMapper.claimCalls).isZero();
    }

    @Test
    @DisplayName("支付宝查单补偿对改签差价单只确认支付，不通知订单")
    void alipayQueryCompensationDoesNotNotifyChangePayment() {
        String orderNumber = "1003";
        String outOrderNo = "PCCHG13-1003";
        PayBill changeBill = newBill(1L, outOrderNo, orderNumber, "25.00", "ALIPAY", PayStatus.NO_PAY,
                PayBill.BIZ_CHANGE_DIFF, "CHG13", LocalDateTime.now().minusMinutes(5));
        payments.add(changeBill);
        alipayChannel.paymentQueries.put(outOrderNo, new PaymentQueryResult(PaymentQueryResult.Status.PAID,
                "ALIPAY-T1", new BigDecimal("25.00"), LocalDateTime.now()));
        AlipayProperties properties = new AlipayProperties();
        properties.setEnabled(true);
        AlipayQueryCompensationJob job = new AlipayQueryCompensationJob(payments, channels, persistence,
                notifications, properties);

        job.compensate();

        PayBill paid = payments.findByOutOrderNo(outOrderNo).orElseThrow();
        assertThat(paid.getStatus()).isEqualTo(PayStatus.PAID);
        assertThat(paid.getTradeNumber()).isEqualTo("ALIPAY-T1");
        assertThat(notificationMapper.enqueueCalls).isZero();
        assertThat(notificationMapper.claimCalls).isZero();
    }

    private void addOrderBill(String orderNumber, String amount, String channel) {
        payments.add(newBill(1L, "P" + orderNumber, orderNumber, amount, channel, PayStatus.PAID,
                PayBill.BIZ_ORDER, orderNumber, LocalDateTime.now().minusMinutes(10)));
    }

    private void addChangeBill(String changeNo, String orderNumber, String outOrderNo, String amount,
                               String channel) {
        payments.add(newBill(2L, outOrderNo, orderNumber, amount, channel, PayStatus.PAID,
                PayBill.BIZ_CHANGE_DIFF, changeNo, LocalDateTime.now().minusMinutes(5)));
    }

    private PayBill newBill(Long id, String outOrderNo, String orderNumber, String amount, String channel,
                            PayStatus status, String bizType, String bizNo, LocalDateTime createTime) {
        PayBill bill = new PayBill();
        bill.setId(id);
        bill.setOutOrderNo(outOrderNo);
        bill.setOrderNumber(orderNumber);
        bill.setBizType(bizType);
        bill.setBizNo(bizNo);
        bill.setUserId(7L);
        bill.setAmount(new BigDecimal(amount));
        bill.setChannel(channel);
        bill.setStatus(status);
        bill.setCreateTime(createTime);
        return bill;
    }

    private RefundBillMapper refundMapperProxy() {
        return (RefundBillMapper) Proxy.newProxyInstance(
                RefundBillMapper.class.getClassLoader(),
                new Class<?>[]{RefundBillMapper.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "claim" -> refunds.claim((String) args[0], (LocalDateTime) args[1],
                            (LocalDateTime) args[2]);
                    case "findDue" -> refunds.findDue((LocalDateTime) args[0]);
                    case "confirmOrderSync" -> null;
                    default -> throw new UnsupportedOperationException(method.getName());
                });
    }

    private static final class FakePayBillRepository implements PayBillRepository {

        private final Map<String, PayBill> bills = new LinkedHashMap<>();
        private long nextId = 100;

        private void add(PayBill bill) {
            bills.put(bill.getOutOrderNo(), bill);
        }

        @Override
        public void save(PayBill bill) {
            if (bill.getId() == null) {
                bill.setId(nextId++);
            }
            bills.put(bill.getOutOrderNo(), bill);
        }

        @Override
        public Optional<PayBill> findByOutOrderNo(String outOrderNo) {
            return Optional.ofNullable(bills.get(outOrderNo));
        }

        @Override
        public Optional<PayBill> findByOrderNumber(String orderNumber) {
            return bills.values().stream().
                    filter(bill -> orderNumber.equals(bill.getOrderNumber())).
                    filter(PayBill::isOrderBill).
                    findFirst();
        }

        @Override
        public List<PayBill> findPaidByOrderNumber(String orderNumber) {
            return bills.values().stream().
                    filter(bill -> orderNumber.equals(bill.getOrderNumber())).
                    filter(bill -> PayStatus.PAID == bill.getStatus()).
                    filter(bill -> PayBill.BIZ_ORDER.equals(bill.getBizType())
                            || PayBill.BIZ_CHANGE_DIFF.equals(bill.getBizType())).
                    sorted(Comparator.comparing(PayBill::getId)).
                    toList();
        }

        @Override
        public Optional<PayBill> findById(Long id) {
            return bills.values().stream().filter(bill -> id.equals(bill.getId())).findFirst();
        }

        @Override
        public List<PayBill> findByChannelCreatedBetween(String channel, LocalDateTime from,
                                                         LocalDateTime to, int limit) {
            return bills.values().stream().
                    filter(bill -> channel.equals(bill.getChannel())).
                    filter(bill -> bill.getCreateTime() != null && !bill.getCreateTime().isBefore(from)
                            && bill.getCreateTime().isBefore(to)).
                    limit(limit).
                    toList();
        }

        @Override
        public Optional<PayBill> lockByOutOrderNo(String outOrderNo) {
            return findByOutOrderNo(outOrderNo);
        }

        @Override
        public boolean markPaid(String outOrderNo, String tradeNumber, LocalDateTime payTime) {
            PayBill bill = bills.get(outOrderNo);
            if (bill == null || bill.getStatus() != PayStatus.NO_PAY) {
                return false;
            }
            bill.setStatus(PayStatus.PAID);
            bill.setTradeNumber(tradeNumber);
            bill.setPayTime(payTime);
            return true;
        }

        @Override
        public boolean markRefunded(String outOrderNo) {
            PayBill bill = bills.get(outOrderNo);
            if (bill == null || bill.getStatus() != PayStatus.PAID) {
                return false;
            }
            bill.setStatus(PayStatus.REFUNDED);
            return true;
        }

        @Override
        public List<PayBill> findAlipayQueryCandidates(LocalDateTime now, LocalDateTime createdAfter,
                                                       LocalDateTime createdBefore, int limit) {
            return bills.values().stream().
                    filter(bill -> "ALIPAY".equals(bill.getChannel())).
                    filter(bill -> bill.getStatus() == PayStatus.NO_PAY).
                    filter(bill -> bill.getCreateTime() != null
                            && !bill.getCreateTime().isBefore(createdAfter)
                            && !bill.getCreateTime().isAfter(createdBefore)).
                    filter(bill -> bill.getNextQueryTime() == null || !bill.getNextQueryTime().isAfter(now)).
                    limit(limit).
                    toList();
        }

        @Override
        public boolean claimQuery(String outOrderNo, LocalDateTime now, LocalDateTime leaseUntil) {
            PayBill bill = bills.get(outOrderNo);
            if (bill == null || !"ALIPAY".equals(bill.getChannel()) || bill.getStatus() != PayStatus.NO_PAY
                    || (bill.getNextQueryTime() != null && bill.getNextQueryTime().isAfter(now))) {
                return false;
            }
            bill.setNextQueryTime(leaseUntil);
            bill.setQueryCount((bill.getQueryCount() == null ? 0 : bill.getQueryCount()) + 1);
            return true;
        }

        @Override
        public void scheduleNextQuery(String outOrderNo, LocalDateTime nextQueryTime) {
            PayBill bill = bills.get(outOrderNo);
            if (bill != null) {
                bill.setNextQueryTime(nextQueryTime);
            }
        }
    }

    private static final class FakeRefundBillRepository implements RefundBillRepository {

        private final Map<String, RefundBill> refunds = new LinkedHashMap<>();
        private final Map<String, LocalDateTime> nextAttempts = new HashMap<>();
        private long nextId = 1000;

        private int claim(String outOrderNo, LocalDateTime now, LocalDateTime next) {
            RefundBill refund = refunds.get(outOrderNo);
            LocalDateTime nextAttempt = nextAttempts.getOrDefault(outOrderNo, LocalDateTime.MIN);
            if (refund == null || refund.getStatus() != RefundBill.STATUS_PROCESSING
                    || nextAttempt.isAfter(now)) {
                return 0;
            }
            nextAttempts.put(outOrderNo, next);
            return 1;
        }

        private List<String> findDue(LocalDateTime now) {
            return refunds.values().stream().
                    filter(refund -> refund.getStatus() == RefundBill.STATUS_PROCESSING).
                    filter(refund -> !refund.isAggregate()).
                    filter(refund -> !nextAttempts.getOrDefault(refund.getOutOrderNo(), LocalDateTime.MIN)
                            .isAfter(now)).
                    map(RefundBill::getOutOrderNo).
                    toList();
        }

        @Override
        public void save(RefundBill refundBill) {
            if (refundBill.getId() == null) {
                refundBill.setId(nextId++);
            }
            if (refundBill.getAggregateFlag() == null) {
                refundBill.setAggregateFlag(0);
            }
            refunds.put(refundBill.getOutOrderNo(), refundBill);
            nextAttempts.put(refundBill.getOutOrderNo(), LocalDateTime.now());
        }

        @Override
        public Optional<RefundBill> findByOutOrderNo(String outOrderNo) {
            return Optional.ofNullable(refunds.get(outOrderNo));
        }

        @Override
        public Optional<RefundBill> findByOrderNumber(String orderNumber) {
            return refunds.values().stream().
                    filter(refund -> orderNumber.equals(refund.getOrderNumber())).
                    filter(refund -> !refund.isAggregate()).
                    findFirst();
        }

        @Override
        public List<RefundBill> listByOrderNumber(String orderNumber) {
            return refunds.values().stream().
                    filter(refund -> orderNumber.equals(refund.getOrderNumber())).
                    toList();
        }

        @Override
        public List<RefundBill> findByCreatedBetween(LocalDateTime from, LocalDateTime to, int limit) {
            return refunds.values().stream().
                    filter(refund -> !refund.isAggregate()).
                    limit(limit).
                    toList();
        }

        @Override
        public BigDecimal sumActiveAmountByOrderNumber(String orderNumber) {
            return refunds.values().stream().
                    filter(refund -> orderNumber.equals(refund.getOrderNumber())).
                    filter(refund -> !refund.isAggregate()).
                    filter(refund -> refund.getStatus() == RefundBill.STATUS_PROCESSING
                            || refund.getStatus() == RefundBill.STATUS_SUCCESS).
                    map(RefundBill::getAmount).
                    reduce(BigDecimal.ZERO, BigDecimal::add);
        }

        @Override
        public boolean markSuccess(String outOrderNo, LocalDateTime refundTime) {
            RefundBill refund = refunds.get(outOrderNo);
            if (refund == null || refund.getStatus() != RefundBill.STATUS_PROCESSING) {
                return false;
            }
            refund.setStatus(RefundBill.STATUS_SUCCESS);
            refund.setRefundTime(refundTime);
            return true;
        }

        @Override
        public boolean markFailed(String outOrderNo, String reason) {
            RefundBill refund = refunds.get(outOrderNo);
            if (refund == null || refund.getStatus() != RefundBill.STATUS_PROCESSING) {
                return false;
            }
            refund.setStatus(RefundBill.STATUS_FAILED);
            refund.setFailReason(reason);
            return true;
        }
    }

    private static final class FakeChannel implements PaymentChannel {

        private final String code;
        private final FakePayBillRepository payments;
        private final Map<String, PaymentQueryResult> paymentQueries = new HashMap<>();
        private final Map<String, BigDecimal> refunded = new LinkedHashMap<>();
        private final Map<String, Integer> refundCalls = new LinkedHashMap<>();
        private final Set<String> failPayBillOutOrderNos = new HashSet<>();

        private FakeChannel(String code, FakePayBillRepository payments) {
            this.code = code;
            this.payments = payments;
        }

        @Override
        public String code() {
            return code;
        }

        @Override
        public PayCreateResult create(PayBill bill) {
            return new PayCreateResult(bill.getOutOrderNo(), "mock://pay/" + bill.getOutOrderNo(), code);
        }

        @Override
        public boolean verifyCallback(PayCallbackRequest request) {
            return payments.findByOutOrderNo(request.outOrderNo()).
                    map(PayBill::getAmount).
                    filter(amount -> request.amount() != null && amount.compareTo(request.amount()) == 0).
                    isPresent();
        }

        @Override
        public RefundResult refund(PayBill bill, String refundNumber, BigDecimal amount) {
            refundCalls.merge(refundNumber, 1, Integer::sum);
            if (failPayBillOutOrderNos.contains(bill.getOutOrderNo())) {
                return new RefundResult(false, "渠道拒绝退款");
            }
            refunded.put(refundNumber, amount);
            return new RefundResult(true, "退款成功");
        }

        @Override
        public RefundQueryStatus queryRefund(PayBill bill, String refundNumber) {
            return queryRefundDetail(bill, refundNumber).status();
        }

        @Override
        public RefundQueryResult queryRefundDetail(PayBill bill, String refundNumber) {
            return refunded.containsKey(refundNumber)
                    ? new RefundQueryResult(RefundQueryStatus.SUCCEEDED, refunded.get(refundNumber))
                    : new RefundQueryResult(RefundQueryStatus.NOT_FOUND, null);
        }

        @Override
        public PaymentQueryResult query(PayBill bill) {
            return paymentQueries.getOrDefault(bill.getOutOrderNo(), PaymentQueryResult.notFound());
        }
    }

    private static final class FakeNotificationMapper implements PayOrderNotificationMapper {

        private int enqueueCalls;
        private int claimCalls;

        @Override
        public void enqueue(String orderNumber, String operation, LocalDateTime now, String traceparent) {
            enqueueCalls++;
        }

        @Override
        public List<Notification> findDue(LocalDateTime now) {
            return List.of();
        }

        @Override
        public int claim(String orderNumber, String operation, LocalDateTime now, LocalDateTime next) {
            claimCalls++;
            return 0;
        }

        @Override
        public void acknowledge(String orderNumber, String operation) {
        }
    }
}
