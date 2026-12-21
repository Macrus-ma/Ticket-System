package com.ticket.pay.service.impl;

import com.ticket.api.pay.enums.PayStatus;
import com.ticket.pay.channel.ChannelBillProvider;
import com.ticket.pay.channel.ChannelBillRecord;
import com.ticket.pay.channel.ChannelBillUnavailableException;
import com.ticket.pay.channel.PayCallbackRequest;
import com.ticket.pay.channel.PayCreateResult;
import com.ticket.pay.channel.PaymentChannel;
import com.ticket.pay.channel.PaymentQueryResult;
import com.ticket.pay.channel.RefundQueryResult;
import com.ticket.pay.channel.RefundResult;
import com.ticket.pay.config.ChannelReconcileProperties;
import com.ticket.pay.dto.ChannelReconcileCommand;
import com.ticket.pay.dto.ChannelReconcileReport;
import com.ticket.pay.entity.ChannelReconcileBatch;
import com.ticket.pay.entity.ChannelReconcileFinding;
import com.ticket.pay.entity.PayBill;
import com.ticket.pay.entity.RefundBill;
import com.ticket.pay.enums.ChannelReconcileFindingType;
import com.ticket.pay.enums.ChannelReconcileSource;
import com.ticket.pay.enums.ChannelReconcileStatus;
import com.ticket.pay.repository.ChannelReconcileBatchRepository;
import com.ticket.pay.repository.ChannelReconcileFindingRepository;
import com.ticket.pay.repository.PayBillRepository;
import com.ticket.pay.repository.RefundBillRepository;
import com.ticket.pay.support.ChannelBillProviderRegistry;
import com.ticket.pay.support.PaymentChannelRegistry;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.Serializable;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

class ChannelReconcileServiceImplTest {

    private static final LocalDateTime FROM = LocalDateTime.of(2026, 12, 19, 0, 0);
    private static final LocalDateTime TO = LocalDateTime.of(2026, 12, 20, 0, 0);

    @Test
    @DisplayName("日账单对账识别支付和退款的跨状态、金额、渠道独有与本地无单差异")
    void reconcilesWithBill() {
        InMemoryPayBillRepository payments = new InMemoryPayBillRepository();
        InMemoryRefundBillRepository refunds = new InMemoryRefundBillRepository();
        PayBill p1 = payment(1L, "P0001", "0001", "100.00", PayStatus.NO_PAY);
        PayBill p2 = payment(2L, "P0002", "0002", "100.00", PayStatus.PAID);
        PayBill p3 = payment(3L, "P0003", "0003", "100.00", PayStatus.PAID);
        PayBill p4 = payment(4L, "P0004", "0004", "50.00", PayStatus.PAID);
        payments.saveAll(List.of(p1, p2, p3, p4));
        refunds.saveAll(List.of(
                refund(1L, "R0001", 2L, "0002", "30.00", RefundBill.STATUS_PROCESSING),
                refund(2L, "R0002", 4L, "0004", "20.00", RefundBill.STATUS_SUCCESS),
                refund(3L, "R0003", 4L, "0004", "10.00", RefundBill.STATUS_SUCCESS),
                refund(4L, "R0006", 4L, "0004", "25.00", RefundBill.STATUS_SUCCESS)));
        FakeChannel channel = new FakeChannel();
        channel.paymentQuery("P0003", PaymentQueryResult.notFound());
        channel.refundQuery("R0003", new RefundQueryResult(PaymentChannel.RefundQueryStatus.NOT_FOUND, null));
        List<ChannelBillRecord> bill = List.of(
                bill(ChannelBillRecord.Type.PAYMENT, "P0001", "T1", "100.00", null),
                bill(ChannelBillRecord.Type.PAYMENT, "P0002", "T2", "90.00", null),
                bill(ChannelBillRecord.Type.PAYMENT, "P0004", "T4", "50.00", null),
                bill(ChannelBillRecord.Type.PAYMENT, "P0005", "T5", "20.00", null),
                bill(ChannelBillRecord.Type.REFUND, "P0001", "T1", "30.00", "R0001"),
                bill(ChannelBillRecord.Type.REFUND, "P0004", "T4", "20.00", "R0002"),
                bill(ChannelBillRecord.Type.REFUND, "P0004", "T4", "20.00", "R0006"),
                bill(ChannelBillRecord.Type.REFUND, "P0004", "T4", "5.00", "R0009"));
        InMemoryChannelReconcileBatchRepository batches = new InMemoryChannelReconcileBatchRepository();
        InMemoryChannelReconcileFindingRepository findings = new InMemoryChannelReconcileFindingRepository();
        ChannelReconcileServiceImpl service = service(payments, refunds, channel, batches, findings,
                new FakeBillProvider(bill));

        ChannelReconcileReport report = service.reconcile(command());

        assertThat(report.batch().getSource()).isEqualTo(ChannelReconcileSource.BILL);
        assertThat(report.batch().getStatus()).isEqualTo(ChannelReconcileStatus.SUCCESS);
        assertThat(report.batch().getScannedPaymentCount()).isEqualTo(4);
        assertThat(report.batch().getScannedRefundCount()).isEqualTo(4);
        assertThat(report.batch().getChannelBillCount()).isEqualTo(8);
        assertThat(types(report)).containsExactlyInAnyOrder(
                ChannelReconcileFindingType.CHANNEL_PAID_LOCAL_NOT_PAID,
                ChannelReconcileFindingType.PAY_AMOUNT_MISMATCH,
                ChannelReconcileFindingType.LOCAL_PAID_CHANNEL_NOT_FOUND,
                ChannelReconcileFindingType.CHANNEL_ONLY_PAYMENT,
                ChannelReconcileFindingType.CHANNEL_REFUND_SUCCESS_LOCAL_NOT_SUCCESS,
                ChannelReconcileFindingType.REFUND_AMOUNT_MISMATCH,
                ChannelReconcileFindingType.LOCAL_REFUND_SUCCESS_CHANNEL_NOT_SUCCESS,
                ChannelReconcileFindingType.CHANNEL_ONLY_REFUND);
        assertThat(report.findings()).anySatisfy(finding -> {
            assertThat(finding.getFindingType()).isEqualTo(ChannelReconcileFindingType.CHANNEL_ONLY_PAYMENT);
            assertThat(finding.getBizNo()).isEqualTo("P0005");
            assertThat(finding.getOrderNumber()).isEqualTo("0005");
        });
        assertThat(findings.findings).hasSize(8);
        assertThat(batches.batch.getFindingCount()).isEqualTo(8);
    }

    @Test
    @DisplayName("日账单不可用时降级逐笔查单并标记 BILL_FALLBACK")
    void fallsBackToChannelQueriesWhenBillUnavailable() {
        InMemoryPayBillRepository payments = new InMemoryPayBillRepository();
        InMemoryRefundBillRepository refunds = new InMemoryRefundBillRepository();
        payments.saveAll(List.of(
                payment(1L, "P0001", "0001", "100.00", PayStatus.NO_PAY),
                payment(2L, "P0002", "0002", "100.00", PayStatus.PAID),
                payment(3L, "P0003", "0003", "100.00", PayStatus.PAID)));
        refunds.saveAll(List.of(
                refund(1L, "R0001", 2L, "0002", "30.00", RefundBill.STATUS_PROCESSING),
                refund(2L, "R0002", 2L, "0002", "20.00", RefundBill.STATUS_SUCCESS)));
        FakeChannel channel = new FakeChannel();
        channel.paymentQuery("P0001", new PaymentQueryResult(PaymentQueryResult.Status.PAID,
                "T1", new BigDecimal("100.00"), LocalDateTime.now()));
        channel.paymentQuery("P0002", PaymentQueryResult.notFound());
        channel.paymentQuery("P0003", PaymentQueryResult.unknown());
        channel.refundQuery("R0001", new RefundQueryResult(PaymentChannel.RefundQueryStatus.SUCCEEDED,
                new BigDecimal("30.00")));
        channel.refundQuery("R0002", new RefundQueryResult(PaymentChannel.RefundQueryStatus.SUCCEEDED,
                new BigDecimal("15.00")));
        InMemoryChannelReconcileBatchRepository batches = new InMemoryChannelReconcileBatchRepository();
        InMemoryChannelReconcileFindingRepository findings = new InMemoryChannelReconcileFindingRepository();
        ChannelReconcileServiceImpl service = service(payments, refunds, channel, batches, findings,
                new FakeBillProvider(null));

        ChannelReconcileReport report = service.reconcile(command());

        assertThat(report.batch().getSource()).isEqualTo(ChannelReconcileSource.BILL_FALLBACK);
        assertThat(report.batch().getStatus()).isEqualTo(ChannelReconcileStatus.PARTIAL);
        assertThat(report.batch().getErrorMessage()).contains("日账单降级");
        assertThat(types(report)).containsExactlyInAnyOrder(
                ChannelReconcileFindingType.CHANNEL_PAID_LOCAL_NOT_PAID,
                ChannelReconcileFindingType.LOCAL_PAID_CHANNEL_NOT_FOUND,
                ChannelReconcileFindingType.CHANNEL_REFUND_SUCCESS_LOCAL_NOT_SUCCESS,
                ChannelReconcileFindingType.REFUND_AMOUNT_MISMATCH,
                ChannelReconcileFindingType.UNKNOWN);
        assertThat(report.batch().getChannelBillCount()).isZero();
    }

    @Test
    @DisplayName("无账单能力的渠道走 QUERY_ONLY 并仍能比对逐笔查询结果")
    void queryOnlyChannel() {
        InMemoryPayBillRepository payments = new InMemoryPayBillRepository();
        payments.saveAll(List.of(payment(1L, "P0001", "0001", "100.00", PayStatus.NO_PAY)));
        FakeChannel channel = new FakeChannel();
        channel.paymentQuery("P0001", new PaymentQueryResult(PaymentQueryResult.Status.PAID,
                "T1", new BigDecimal("100.00"), LocalDateTime.now()));
        InMemoryChannelReconcileBatchRepository batches = new InMemoryChannelReconcileBatchRepository();
        InMemoryChannelReconcileFindingRepository findings = new InMemoryChannelReconcileFindingRepository();
        ChannelReconcileServiceImpl service = new ChannelReconcileServiceImpl(
                payments, new InMemoryRefundBillRepository(), new PaymentChannelRegistry(List.of(channel), "ALIPAY"),
                new ChannelBillProviderRegistry(List.of()), batches, findings,
                new ChannelReconcileProperties());

        ChannelReconcileReport report = service.reconcile(command());

        assertThat(report.batch().getSource()).isEqualTo(ChannelReconcileSource.QUERY_ONLY);
        assertThat(types(report)).containsExactly(ChannelReconcileFindingType.CHANNEL_PAID_LOCAL_NOT_PAID);
    }

    @Test
    @DisplayName("对账执行异常时批次标记 FAILED，保留错误摘要并刷新完成时间")
    void marksBatchFailedWhenReconcileThrows() {
        InMemoryPayBillRepository payments = new InMemoryPayBillRepository();
        payments.failOnQuery(new IllegalStateException("本地支付单查询失败"));
        InMemoryRefundBillRepository refunds = new InMemoryRefundBillRepository();
        InMemoryChannelReconcileBatchRepository batches = new InMemoryChannelReconcileBatchRepository();
        InMemoryChannelReconcileFindingRepository findings = new InMemoryChannelReconcileFindingRepository();
        ChannelReconcileServiceImpl service = service(payments, refunds, new FakeChannel(), batches, findings, null);

        ChannelReconcileReport report = service.reconcile(command());

        assertThat(report.batch().getStatus()).isEqualTo(ChannelReconcileStatus.FAILED);
        assertThat(report.batch().getErrorMessage()).contains("本地支付单查询失败");
        assertThat(report.batch().getFinishedAt()).isNotNull();
        assertThat(batches.batch.getStatus()).isEqualTo(ChannelReconcileStatus.FAILED);
        assertThat(findings.findings).isEmpty();
    }

    private ChannelReconcileServiceImpl service(PayBillRepository payments, RefundBillRepository refunds,
                                               PaymentChannel channel,
                                               ChannelReconcileBatchRepository batches,
                                               ChannelReconcileFindingRepository findings,
                                               ChannelBillProvider provider) {
        return new ChannelReconcileServiceImpl(payments, refunds,
                new PaymentChannelRegistry(List.of(channel), "ALIPAY"),
                new ChannelBillProviderRegistry(provider == null ? List.of() : List.of(provider)),
                batches, findings, new ChannelReconcileProperties());
    }

    private ChannelReconcileCommand command() {
        return new ChannelReconcileCommand("ALIPAY", FROM, TO, "TEST", null);
    }

    private List<ChannelReconcileFindingType> types(ChannelReconcileReport report) {
        return report.findings().stream().map(ChannelReconcileFinding::getFindingType).toList();
    }

    private PayBill payment(Long id, String outOrderNo, String orderNumber, String amount, PayStatus status) {
        PayBill bill = new PayBill();
        bill.setId(id);
        bill.setOutOrderNo(outOrderNo);
        bill.setOrderNumber(orderNumber);
        bill.setUserId(1L);
        bill.setAmount(new BigDecimal(amount));
        bill.setChannel("ALIPAY");
        bill.setStatus(status);
        bill.setCreateTime(LocalDateTime.of(2026, 12, 19, 9, 0));
        return bill;
    }

    private RefundBill refund(Long id, String outOrderNo, Long payBillId, String orderNumber,
                              String amount, int status) {
        RefundBill bill = new RefundBill();
        bill.setId(id);
        bill.setOutOrderNo(outOrderNo);
        bill.setPayBillId(payBillId);
        bill.setOrderNumber(orderNumber);
        bill.setAmount(new BigDecimal(amount));
        bill.setStatus(status);
        bill.setCreateTime(LocalDateTime.of(2026, 12, 19, 10, 0));
        return bill;
    }

    private ChannelBillRecord bill(ChannelBillRecord.Type type, String outTradeNo, String tradeNo,
                                   String amount, String refundRequestNo) {
        return new ChannelBillRecord(type, outTradeNo, tradeNo, new BigDecimal(amount), refundRequestNo, null);
    }

    private static final class FakeBillProvider implements ChannelBillProvider {

        private final List<ChannelBillRecord> records;

        private FakeBillProvider(List<ChannelBillRecord> records) {
            this.records = records;
        }

        @Override
        public String channelCode() {
            return "ALIPAY";
        }

        @Override
        public List<ChannelBillRecord> fetch(LocalDate billDate) {
            if (records == null) {
                throw new ChannelBillUnavailableException("账单未生成");
            }
            return records;
        }
    }

    private static final class FakeChannel implements PaymentChannel {

        private final Map<String, PaymentQueryResult> payments = new HashMap<>();
        private final Map<String, RefundQueryResult> refunds = new HashMap<>();

        private void paymentQuery(String outOrderNo, PaymentQueryResult result) {
            payments.put(outOrderNo, result);
        }

        private void refundQuery(String refundNo, RefundQueryResult result) {
            refunds.put(refundNo, result);
        }

        @Override
        public String code() {
            return "ALIPAY";
        }

        @Override
        public PayCreateResult create(PayBill bill) {
            throw new UnsupportedOperationException();
        }

        @Override
        public boolean verifyCallback(PayCallbackRequest request) {
            return false;
        }

        @Override
        public RefundResult refund(PayBill bill, String refundNumber, BigDecimal amount) {
            throw new UnsupportedOperationException();
        }

        @Override
        public RefundQueryStatus queryRefund(PayBill bill, String refundNumber) {
            return queryRefundDetail(bill, refundNumber).status();
        }

        @Override
        public RefundQueryResult queryRefundDetail(PayBill bill, String refundNumber) {
            return refunds.getOrDefault(refundNumber,
                    new RefundQueryResult(RefundQueryStatus.NOT_FOUND, null));
        }

        @Override
        public PaymentQueryResult query(PayBill bill) {
            return payments.getOrDefault(bill.getOutOrderNo(), PaymentQueryResult.notFound());
        }
    }

    private static final class InMemoryPayBillRepository extends TestRepositorySupport<PayBill>
            implements PayBillRepository {

        private final Map<String, PayBill> payments = new HashMap<>();
        private RuntimeException queryFailure;

        private InMemoryPayBillRepository failOnQuery(RuntimeException failure) {
            this.queryFailure = failure;
            return this;
        }

        private void saveAll(List<PayBill> bills) {
            bills.forEach(bill -> payments.put(bill.getOutOrderNo(), bill));
        }

        @Override
        public boolean save(PayBill bill) {
            payments.put(bill.getOutOrderNo(), bill);
            return true;
        }

        @Override
        public Optional<PayBill> findByOutOrderNo(String outOrderNo) {
            return Optional.ofNullable(payments.get(outOrderNo));
        }

        @Override
        public Optional<PayBill> findByOrderNumber(String orderNumber) {
            return payments.values().stream().filter(bill -> orderNumber.equals(bill.getOrderNumber())).
                    findFirst();
        }

        @Override
        public List<PayBill> findPaidByOrderNumber(String orderNumber) {
            return payments.values().stream().
                    filter(bill -> orderNumber.equals(bill.getOrderNumber())).
                    filter(bill -> bill.getStatus() == PayStatus.PAID).
                    toList();
        }

        @Override
        public Optional<PayBill> getOptById(Serializable id) {
            return payments.values().stream().filter(bill -> id.equals(bill.getId())).findFirst();
        }

        @Override
        public List<PayBill> findByChannelCreatedBetween(String channel, LocalDateTime from,
                                                         LocalDateTime to, int limit) {
            if (queryFailure != null) {
                throw queryFailure;
            }
            return payments.values().stream().
                    filter(bill -> channel.equals(bill.getChannel())).
                    filter(bill -> !bill.getCreateTime().isBefore(from) && bill.getCreateTime().isBefore(to)).
                    limit(limit).toList();
        }

        @Override
        public Optional<PayBill> lockByOutOrderNo(String outOrderNo) {
            return findByOutOrderNo(outOrderNo);
        }

        @Override
        public boolean markPaid(String outOrderNo, String tradeNumber, LocalDateTime payTime) {
            return false;
        }

        @Override
        public boolean markRefunded(String outOrderNo) {
            return false;
        }

        @Override
        public List<PayBill> findAlipayQueryCandidates(LocalDateTime now, LocalDateTime createdAfter,
                                                       LocalDateTime createdBefore, int limit) {
            return List.of();
        }

        @Override
        public boolean claimQuery(String outOrderNo, LocalDateTime now, LocalDateTime leaseUntil) {
            return false;
        }

        @Override
        public void scheduleNextQuery(String outOrderNo, LocalDateTime nextQueryTime) {
        }
    }

    private static final class InMemoryRefundBillRepository extends TestRepositorySupport<RefundBill>
            implements RefundBillRepository {

        private final Map<String, RefundBill> refunds = new HashMap<>();

        private void saveAll(List<RefundBill> bills) {
            bills.forEach(bill -> refunds.put(bill.getOutOrderNo(), bill));
        }

        @Override
        public boolean save(RefundBill refundBill) {
            refunds.put(refundBill.getOutOrderNo(), refundBill);
            return true;
        }

        @Override
        public Optional<RefundBill> findByOutOrderNo(String outOrderNo) {
            return Optional.ofNullable(refunds.get(outOrderNo));
        }

        @Override
        public Optional<RefundBill> findByOrderNumber(String orderNumber) {
            return refunds.values().stream().filter(bill -> orderNumber.equals(bill.getOrderNumber())).
                    findFirst();
        }

        @Override
        public List<RefundBill> listByOrderNumber(String orderNumber) {
            return refunds.values().stream().filter(bill -> orderNumber.equals(bill.getOrderNumber())).toList();
        }

        @Override
        public List<RefundBill> findByCreatedBetween(LocalDateTime from, LocalDateTime to, int limit) {
            return refunds.values().stream().
                    filter(bill -> !bill.getCreateTime().isBefore(from) && bill.getCreateTime().isBefore(to)).
                    limit(limit).toList();
        }

        @Override
        public BigDecimal sumActiveAmountByOrderNumber(String orderNumber) {
            return BigDecimal.ZERO;
        }

        @Override
        public boolean markSuccess(String outOrderNo, LocalDateTime refundTime) {
            return false;
        }

        @Override
        public boolean markFailed(String outOrderNo, String reason) {
            return false;
        }
    }

    private static final class InMemoryChannelReconcileBatchRepository
            extends TestRepositorySupport<ChannelReconcileBatch> implements ChannelReconcileBatchRepository {

        private ChannelReconcileBatch batch;

        @Override
        public boolean save(ChannelReconcileBatch batch) {
            this.batch = batch;
            return true;
        }

        @Override
        public boolean updateById(ChannelReconcileBatch batch) {
            this.batch = batch;
            return true;
        }

        @Override
        public Optional<ChannelReconcileBatch> findBatchByNo(String batchNo) {
            return Optional.ofNullable(batch);
        }

        @Override
        public List<ChannelReconcileBatch> findRecentBatches(int limit) {
            return batch == null ? List.of() : List.of(batch);
        }
    }

    private static final class InMemoryChannelReconcileFindingRepository
            extends TestRepositorySupport<ChannelReconcileFinding> implements ChannelReconcileFindingRepository {

        private final List<ChannelReconcileFinding> findings = new ArrayList<>();

        @Override
        public boolean saveBatch(Collection<ChannelReconcileFinding> entityList) {
            findings.addAll(entityList);
            return true;
        }

        @Override
        public List<ChannelReconcileFinding> findFindings(String batchNo, int limit) {
            return findings.stream().limit(limit).toList();
        }
    }
}
