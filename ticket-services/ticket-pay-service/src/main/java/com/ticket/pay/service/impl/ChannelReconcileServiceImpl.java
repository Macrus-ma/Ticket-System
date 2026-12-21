package com.ticket.pay.service.impl;

import com.ticket.common.core.api.ResultCode;
import com.ticket.common.core.exception.BusinessException;
import com.ticket.common.core.util.SnowflakeIdGenerator;
import com.ticket.pay.channel.ChannelBillProvider;
import com.ticket.pay.channel.ChannelBillRecord;
import com.ticket.pay.channel.PaymentChannel;
import com.ticket.pay.channel.PaymentQueryResult;
import com.ticket.pay.channel.RefundQueryResult;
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
import com.ticket.pay.service.ChannelReconcileService;
import com.ticket.pay.support.ChannelBillProviderRegistry;
import com.ticket.pay.support.PaymentChannelRegistry;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * 渠道侧对账：T+1 优先下载支付宝交易账单，将渠道流水与本地支付/退款单逐笔比对；
 * 账单不可用时降级为 trade.query/refund.query，并标记 BILL_FALLBACK。
 * <p>
 * 主对账只报告，不自动修改支付/退款状态；所有差异落对账明细，人工处理。
 * 日账单只包含渠道已成功的交易/退款，因此本地成功但账单无记录的单会再查单确认，避免跨日/跨窗口误报。
 * </p>
 */
@Service
@RequiredArgsConstructor
public class ChannelReconcileServiceImpl implements ChannelReconcileService {

    private static final Logger log = LoggerFactory.getLogger(ChannelReconcileServiceImpl.class);

    private static final String BIZ_PAY = "PAY";
    private static final String BIZ_REFUND = "REFUND";
    private static final String DEFAULT_CHANNEL = "ALIPAY";
    private static final int MAX_ERROR_LENGTH = 500;

    private final PayBillRepository payBillRepository;

    private final RefundBillRepository refundBillRepository;

    private final PaymentChannelRegistry paymentChannelRegistry;

    private final ChannelBillProviderRegistry channelBillProviderRegistry;

    private final ChannelReconcileBatchRepository batchRepository;

    private final ChannelReconcileFindingRepository findingRepository;

    private final ChannelReconcileProperties properties;

    @Override
    public ChannelReconcileReport reconcile(ChannelReconcileCommand command) {
        LocalDateTime now = LocalDateTime.now();
        LocalDateTime to = command.to() == null ? LocalDate.now().atStartOfDay() : command.to();
        LocalDateTime from = command.from() == null ? to.minusDays(1) : command.from();
        validateWindow(from, to);
        String channelCode = normalizeChannel(command.channel());
        ChannelReconcileBatch batch = prepareBatch(command, channelCode, from, to, now);
        batchRepository.save(batch);
        RunContext context = new RunContext(batch, now);
        try {
            executeReconcile(context, channelCode, from, to);
        } catch (RuntimeException e) {
            log.error("渠道对账执行失败 batchNo={} channel={}", batch.getBatchNo(), channelCode, e);
            batch.setStatus(ChannelReconcileStatus.FAILED);
            batch.setErrorMessage(trim(e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage()));
        }
        finishBatch(batch);
        return new ChannelReconcileReport(batch, context.findings);
    }

    private ChannelReconcileBatch prepareBatch(ChannelReconcileCommand command, String channelCode,
                                               LocalDateTime from, LocalDateTime to, LocalDateTime now) {
        ChannelReconcileBatch batch = ChannelReconcileBatch.builder().
                batchNo("REC" + SnowflakeIdGenerator.getInstance().nextId()).
                channel(channelCode).
                source(ChannelReconcileSource.QUERY_ONLY).
                windowStart(from).
                windowEnd(to).
                status(ChannelReconcileStatus.RUNNING).
                triggerType(command.triggerType()).
                operatorId(command.operatorId()).
                startedAt(now).
                build();
        batch.setCreateTime(now);
        return batch;
    }

    private void executeReconcile(RunContext context, String channelCode, LocalDateTime from, LocalDateTime to) {
        PaymentChannel channel = paymentChannelRegistry.resolve(channelCode);
        LocalData localData = loadLocalData(context, channelCode, from, to);
        Optional<ChannelBillProvider> provider = channelBillProviderRegistry.find(channelCode);
        BillLoad billLoad = loadBills(provider, from, to);
        reconcile(context, channel, localData, provider, billLoad);
        ChannelReconcileBatch batch = context.batch;
        batch.setFindingCount(context.findings.size());
        batch.setStatus(context.unknown ? ChannelReconcileStatus.PARTIAL : ChannelReconcileStatus.SUCCESS);
        findingRepository.saveBatch(context.findings);
    }

    private LocalData loadLocalData(RunContext context, String channelCode, LocalDateTime from, LocalDateTime to) {
        List<PayBill> localPayments = payBillRepository.findByChannelCreatedBetween(channelCode, from, to,
                Math.max(1, properties.getMaxScan()));
        List<RefundBill> localRefunds = localRefunds(channelCode, from, to);
        if (localPayments.size() >= properties.getMaxScan() || localRefunds.size() >= properties.getMaxScan()) {
            context.unknown = true;
        }
        context.batch.setScannedPaymentCount(localPayments.size());
        context.batch.setScannedRefundCount(localRefunds.size());
        return new LocalData(localPayments, localRefunds);
    }

    private void reconcile(RunContext context, PaymentChannel channel, LocalData localData,
                           Optional<ChannelBillProvider> provider, BillLoad billLoad) {
        ChannelReconcileBatch batch = context.batch;
        if (billLoad.available()) {
            batch.setSource(ChannelReconcileSource.BILL);
            batch.setChannelBillCount(billLoad.records().size());
            reconcileWithBill(context, channel, localData.payments(), localData.refunds(), billLoad.records());
            return;
        }
        batch.setSource(provider.isPresent()
                ? ChannelReconcileSource.BILL_FALLBACK : ChannelReconcileSource.QUERY_ONLY);
        if (provider.isPresent()) {
            batch.setErrorMessage(trim("日账单降级：" + billLoad.reason()));
        }
        reconcileWithQueries(context, channel, localData.payments(), localData.refunds());
    }

    private void finishBatch(ChannelReconcileBatch batch) {
        batch.setFinishedAt(LocalDateTime.now());
        batchRepository.updateById(batch);
    }

    @Override
    public Optional<ChannelReconcileReport> findReport(String batchNo) {
        return batchRepository.findBatchByNo(batchNo).
                map(batch -> new ChannelReconcileReport(batch, findingRepository.findFindings(batchNo, 2000)));
    }

    @Override
    public List<ChannelReconcileBatch> recentBatches(int limit) {
        return batchRepository.findRecentBatches(limit);
    }

    private List<RefundBill> localRefunds(String channelCode, LocalDateTime from, LocalDateTime to) {
        List<RefundBill> result = new ArrayList<>();
        for (RefundBill refund : refundBillRepository.findByCreatedBetween(from, to, Math.max(1, properties.getMaxScan()))) {
            PayBill pay = refund.getPayBillId() == null ? null
                    : payBillRepository.getOptById(refund.getPayBillId()).orElse(null);
            if (pay != null && channelCode.equalsIgnoreCase(pay.getChannel())) {
                result.add(refund);
            }
        }
        return result;
    }

    private BillLoad loadBills(Optional<ChannelBillProvider> provider, LocalDateTime from, LocalDateTime to) {
        if (provider.isEmpty()) {
            return new BillLoad(false, "渠道未提供日账单", List.of());
        }
        LocalDate start = from.toLocalDate();
        LocalDate end = to.minusNanos(1).toLocalDate();
        List<ChannelBillRecord> records = new ArrayList<>();
        for (LocalDate date = start; !date.isAfter(end); date = date.plusDays(1)) {
            try {
                records.addAll(provider.get().fetch(date));
            } catch (RuntimeException e) {
                return new BillLoad(false, date + " 账单不可用：" + e.getMessage(), List.of());
            }
        }
        if (records.isEmpty()) {
            return new BillLoad(false, "账单无业务明细", List.of());
        }
        return new BillLoad(true, null, records);
    }

    private void reconcileWithBill(RunContext context, PaymentChannel channel, List<PayBill> localPayments,
                                   List<RefundBill> localRefunds, List<ChannelBillRecord> billRecords) {
        Map<String, ChannelBillRecord> billPayments = new HashMap<>();
        Map<String, ChannelBillRecord> billRefunds = new HashMap<>();
        List<ChannelBillRecord> refundsWithoutRequestNo = new ArrayList<>();
        for (ChannelBillRecord record : billRecords) {
            if (record.type() == ChannelBillRecord.Type.PAYMENT) {
                if (record.outTradeNo() != null && !record.outTradeNo().isBlank()) {
                    billPayments.putIfAbsent(record.outTradeNo(), record);
                }
            } else if (record.refundRequestNo() == null || record.refundRequestNo().isBlank()) {
                refundsWithoutRequestNo.add(record);
            } else {
                billRefunds.putIfAbsent(record.refundRequestNo(), record);
            }
        }
        Set<String> processedPayments = new HashSet<>();
        for (ChannelBillRecord record : billPayments.values()) {
            PayBill local = payBillRepository.findByOutOrderNo(record.outTradeNo()).orElse(null);
            if (local == null || !context.batch.getChannel().equalsIgnoreCase(local.getChannel())) {
                addFinding(context, ChannelReconcileFindingType.CHANNEL_ONLY_PAYMENT, BIZ_PAY,
                        record.outTradeNo(), orderNumberFrom(record.outTradeNo()), record.tradeNo(),
                        null, "PAID", null, record.amount(), "渠道账单有支付流水但本地无对应支付单");
            } else {
                comparePayment(context, local, record);
                processedPayments.add(local.getOutOrderNo());
            }
        }
        for (PayBill local : localPayments) {
            if (!processedPayments.contains(local.getOutOrderNo()) && isPaid(local)) {
                verifyPaymentByQuery(context, channel, local);
            }
        }
        Set<String> processedRefunds = new HashSet<>();
        for (ChannelBillRecord record : billRefunds.values()) {
            RefundBill local = refundBillRepository.findByOutOrderNo(record.refundRequestNo()).orElse(null);
            if (local == null) {
                addFinding(context, ChannelReconcileFindingType.CHANNEL_ONLY_REFUND, BIZ_REFUND,
                        record.refundRequestNo(), orderNumberFrom(record.outTradeNo()), record.tradeNo(),
                        null, "REFUND_SUCCESS", null, record.amount(), "渠道账单有退款流水但本地无对应退款单");
            } else {
                compareRefund(context, local, record);
                processedRefunds.add(local.getOutOrderNo());
            }
        }
        for (ChannelBillRecord record : refundsWithoutRequestNo) {
            addFinding(context, ChannelReconcileFindingType.CHANNEL_ONLY_REFUND, BIZ_REFUND,
                    record.tradeNo() == null ? record.outTradeNo() : record.tradeNo(),
                    orderNumberFrom(record.outTradeNo()), record.tradeNo(), null, "REFUND_SUCCESS",
                    null, record.amount(), "渠道账单退款行缺少退款请求号，无法自动匹配本地退款单");
        }
        for (RefundBill local : localRefunds) {
            if (!processedRefunds.contains(local.getOutOrderNo())
                    && Integer.valueOf(RefundBill.STATUS_SUCCESS).equals(local.getStatus())) {
                verifyRefundByQuery(context, channel, local);
            }
        }
    }

    private void reconcileWithQueries(RunContext context, PaymentChannel channel, List<PayBill> localPayments,
                                      List<RefundBill> localRefunds) {
        for (PayBill local : localPayments) {
            verifyPaymentByQuery(context, channel, local);
        }
        for (RefundBill local : localRefunds) {
            verifyRefundByQuery(context, channel, local);
        }
    }

    private void comparePayment(RunContext context, PayBill local, ChannelBillRecord record) {
        String localStatus = statusName(local);
        if (!isPaid(local)) {
            addFinding(context, ChannelReconcileFindingType.CHANNEL_PAID_LOCAL_NOT_PAID, BIZ_PAY,
                    local.getOutOrderNo(), local.getOrderNumber(), record.tradeNo(), localStatus, "PAID",
                    local.getAmount(), record.amount(), "渠道已支付，本地支付单状态为 " + localStatus);
        }
        if (!amountsEqual(local.getAmount(), record.amount())) {
            addFinding(context, ChannelReconcileFindingType.PAY_AMOUNT_MISMATCH, BIZ_PAY,
                    local.getOutOrderNo(), local.getOrderNumber(), record.tradeNo(), localStatus, "PAID",
                    local.getAmount(), record.amount(), "支付金额不一致");
        }
    }

    private void compareRefund(RunContext context, RefundBill local, ChannelBillRecord record) {
        String localStatus = refundStatusName(local);
        if (!Integer.valueOf(RefundBill.STATUS_SUCCESS).equals(local.getStatus())) {
            addFinding(context, ChannelReconcileFindingType.CHANNEL_REFUND_SUCCESS_LOCAL_NOT_SUCCESS, BIZ_REFUND,
                    local.getOutOrderNo(), local.getOrderNumber(), record.tradeNo(), localStatus, "REFUND_SUCCESS",
                    local.getAmount(), record.amount(), "渠道退款成功，本地退款单状态为 " + localStatus);
        }
        if (!amountsEqual(local.getAmount(), record.amount())) {
            addFinding(context, ChannelReconcileFindingType.REFUND_AMOUNT_MISMATCH, BIZ_REFUND,
                    local.getOutOrderNo(), local.getOrderNumber(), record.tradeNo(), localStatus, "REFUND_SUCCESS",
                    local.getAmount(), record.amount(), "退款金额不一致");
        }
    }

    private void verifyPaymentByQuery(RunContext context, PaymentChannel channel, PayBill local) {
        try {
            PaymentQueryResult result = channel.query(local);
            switch (result.status()) {
                case PAID -> {
                    if (!isPaid(local)) {
                        addFinding(context, ChannelReconcileFindingType.CHANNEL_PAID_LOCAL_NOT_PAID, BIZ_PAY,
                                local.getOutOrderNo(), local.getOrderNumber(), result.tradeNumber(),
                                statusName(local), "PAID", local.getAmount(), result.amount(),
                                "渠道已支付，本地支付单状态为 " + statusName(local));
                    }
                    if (!amountsEqual(local.getAmount(), result.amount())) {
                        addFinding(context, ChannelReconcileFindingType.PAY_AMOUNT_MISMATCH, BIZ_PAY,
                                local.getOutOrderNo(), local.getOrderNumber(), result.tradeNumber(),
                                statusName(local), "PAID", local.getAmount(), result.amount(), "支付金额不一致");
                    }
                }
                case NOT_FOUND -> {
                    if (isPaid(local)) {
                        addFinding(context, ChannelReconcileFindingType.LOCAL_PAID_CHANNEL_NOT_FOUND, BIZ_PAY,
                                local.getOutOrderNo(), local.getOrderNumber(), null, statusName(local),
                                "NOT_FOUND", local.getAmount(), null, "本地已支付但渠道查询无此交易");
                    }
                }
                case PENDING, CLOSED -> {
                    if (isPaid(local)) {
                        addFinding(context, ChannelReconcileFindingType.PAY_STATUS_MISMATCH, BIZ_PAY,
                                local.getOutOrderNo(), local.getOrderNumber(), result.tradeNumber(),
                                statusName(local), result.status().name(), local.getAmount(), result.amount(),
                                "本地已支付但渠道状态为 " + result.status().name());
                    }
                }
                case UNKNOWN -> addFinding(context, ChannelReconcileFindingType.UNKNOWN, BIZ_PAY,
                        local.getOutOrderNo(), local.getOrderNumber(), result.tradeNumber(), statusName(local),
                        "UNKNOWN", local.getAmount(), result.amount(), "支付渠道查询结果未知");
            }
        } catch (RuntimeException e) {
            addFinding(context, ChannelReconcileFindingType.UNKNOWN, BIZ_PAY, local.getOutOrderNo(),
                    local.getOrderNumber(), null, statusName(local), "ERROR", local.getAmount(), null,
                    "支付渠道查询异常：" + safeMessage(e));
        }
    }

    private void verifyRefundByQuery(RunContext context, PaymentChannel channel, RefundBill local) {
        try {
            PayBill pay = local.getPayBillId() == null ? null
                    : payBillRepository.getOptById(local.getPayBillId()).orElse(null);
            if (pay == null) {
                addFinding(context, ChannelReconcileFindingType.UNKNOWN, BIZ_REFUND, local.getOutOrderNo(),
                        local.getOrderNumber(), null, refundStatusName(local), "UNKNOWN", local.getAmount(),
                        null, "退款单找不到对应支付单");
                return;
            }
            RefundQueryResult result = channel.queryRefundDetail(pay, local.getOutOrderNo());
            boolean localSuccess = Integer.valueOf(RefundBill.STATUS_SUCCESS).equals(local.getStatus());
            if (localSuccess && result.status() != PaymentChannel.RefundQueryStatus.SUCCEEDED) {
                addFinding(context, ChannelReconcileFindingType.LOCAL_REFUND_SUCCESS_CHANNEL_NOT_SUCCESS, BIZ_REFUND,
                        local.getOutOrderNo(), local.getOrderNumber(), pay.getTradeNumber(), refundStatusName(local),
                        result.status().name(), local.getAmount(), result.amount(),
                        "本地退款成功但渠道状态为 " + result.status().name());
            } else if (!localSuccess && result.status() == PaymentChannel.RefundQueryStatus.SUCCEEDED) {
                addFinding(context, ChannelReconcileFindingType.CHANNEL_REFUND_SUCCESS_LOCAL_NOT_SUCCESS, BIZ_REFUND,
                        local.getOutOrderNo(), local.getOrderNumber(), pay.getTradeNumber(), refundStatusName(local),
                        "SUCCEEDED", local.getAmount(), result.amount(),
                        "渠道退款成功但本地退款单状态为 " + refundStatusName(local));
            }
            if (result.status() == PaymentChannel.RefundQueryStatus.SUCCEEDED
                    && result.amount() != null && !amountsEqual(local.getAmount(), result.amount())) {
                addFinding(context, ChannelReconcileFindingType.REFUND_AMOUNT_MISMATCH, BIZ_REFUND,
                        local.getOutOrderNo(), local.getOrderNumber(), pay.getTradeNumber(),
                        refundStatusName(local), "SUCCEEDED", local.getAmount(), result.amount(), "退款金额不一致");
            }
        } catch (RuntimeException e) {
            addFinding(context, ChannelReconcileFindingType.UNKNOWN, BIZ_REFUND, local.getOutOrderNo(),
                    local.getOrderNumber(), null, refundStatusName(local), "ERROR", local.getAmount(),
                    null, "退款渠道查询异常：" + safeMessage(e));
        }
    }

    private void addFinding(RunContext context, ChannelReconcileFindingType type, String bizType, String bizNo,
                            String orderNumber, String channelTradeNo, String localStatus, String channelStatus,
                            BigDecimal localAmount, BigDecimal channelAmount, String detail) {
        String normalizedBizNo = bizNo == null || bizNo.isBlank() ? "UNKNOWN" : bizNo;
        String key = bizType + "|" + normalizedBizNo + "|" + type.name();
        if (!context.seen.add(key)) {
            return;
        }
        ChannelReconcileFinding finding = ChannelReconcileFinding.builder().
                batchNo(context.batch.getBatchNo()).
                bizType(bizType).
                bizNo(normalizedBizNo).
                orderNumber(orderNumber).
                channel(context.batch.getChannel()).
                channelTradeNo(channelTradeNo).
                findingType(type).
                severity(type.severity()).
                localStatus(localStatus).
                channelStatus(channelStatus).
                localAmount(localAmount).
                channelAmount(channelAmount).
                detail(trim(detail)).
                checkedAt(context.now).
                build();
        finding.setCreateTime(context.now);
        context.findings.add(finding);
        if (type == ChannelReconcileFindingType.UNKNOWN) {
            context.unknown = true;
        }
    }

    private void validateWindow(LocalDateTime from, LocalDateTime to) {
        if (from == null || to == null || !from.isBefore(to)) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "对账窗口必须满足 from < to");
        }
        long days = Duration.between(from, to).toDays();
        if (days > Math.max(1, properties.getMaxWindowDays())) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "对账窗口不能超过 " + properties.getMaxWindowDays() + " 天");
        }
    }

    private String normalizeChannel(String channel) {
        String value = channel == null || channel.isBlank() ? properties.getChannel() : channel;
        if (value == null || value.isBlank()) {
            value = DEFAULT_CHANNEL;
        }
        return value.trim().toUpperCase(Locale.ROOT);
    }

    private boolean isPaid(PayBill bill) {
        return bill.getStatus() == com.ticket.api.pay.enums.PayStatus.PAID
                || bill.getStatus() == com.ticket.api.pay.enums.PayStatus.REFUNDED;
    }

    private boolean amountsEqual(BigDecimal left, BigDecimal right) {
        return left != null && right != null && left.compareTo(right) == 0;
    }

    private String statusName(PayBill bill) {
        return bill.getStatus() == null ? null : bill.getStatus().name();
    }

    private String refundStatusName(RefundBill bill) {
        return switch (bill.getStatus() == null ? 0 : bill.getStatus()) {
            case RefundBill.STATUS_PROCESSING -> "PROCESSING";
            case RefundBill.STATUS_SUCCESS -> "SUCCESS";
            case RefundBill.STATUS_FAILED -> "FAILED";
            default -> "UNKNOWN";
        };
    }

    private String orderNumberFrom(String outTradeNo) {
        if (outTradeNo == null) {
            return null;
        }
        return outTradeNo.matches("P[0-9]+") ? outTradeNo.substring(1) : null;
    }

    private String safeMessage(Throwable error) {
        String message = error.getMessage();
        return message == null || message.isBlank() ? error.getClass().getSimpleName() : message;
    }

    private String trim(String value) {
        if (value == null) {
            return null;
        }
        return value.length() <= MAX_ERROR_LENGTH ? value : value.substring(0, MAX_ERROR_LENGTH);
    }

    private record BillLoad(boolean available, String reason, List<ChannelBillRecord> records) {
    }

    private record LocalData(List<PayBill> payments, List<RefundBill> refunds) {
    }

    private static final class RunContext {

        private final ChannelReconcileBatch batch;
        private final LocalDateTime now;
        private final List<ChannelReconcileFinding> findings = new ArrayList<>();
        private final Set<String> seen = new HashSet<>();
        private boolean unknown;

        private RunContext(ChannelReconcileBatch batch, LocalDateTime now) {
            this.batch = batch;
            this.now = now;
        }
    }
}
