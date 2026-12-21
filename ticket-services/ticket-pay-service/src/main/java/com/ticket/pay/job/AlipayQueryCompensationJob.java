package com.ticket.pay.job;

import com.ticket.pay.channel.AlipayPaymentChannel;
import com.ticket.pay.channel.PaymentChannel;
import com.ticket.pay.channel.PaymentQueryResult;
import com.ticket.pay.config.AlipayProperties;
import com.ticket.pay.entity.PayBill;
import com.ticket.pay.repository.PayBillRepository;
import com.ticket.pay.service.impl.PayOrderNotificationService;
import com.ticket.pay.service.impl.RefundPersistenceService;
import com.ticket.pay.support.PaymentChannelRegistry;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 支付宝支付查单补偿：回调丢失时主动调用 alipay.trade.query，确认成功后复用统一的
 * PaymentPersistenceService 入账与 PayOrderNotificationService 通知订单。
 * <p>
 * 调度语义：只查创建 2 分钟~24 小时之间的 NO_PAY 支付宝单（默认值可配），每 60 秒一批；
 * 查单前用 next_query_time 租约 CAS 认领，查单后按 1/2/4…分钟指数退避（上限 30 分钟），
 * 已关闭/金额不一致的单停止后续查询并告警，避免重复请求渠道或误确认。
 * </p>
 */
@Service
@RequiredArgsConstructor
public class AlipayQueryCompensationJob {

    private static final Logger log = LoggerFactory.getLogger(AlipayQueryCompensationJob.class);

    private final PayBillRepository payBillRepository;

    private final PaymentChannelRegistry paymentChannelRegistry;

    private final RefundPersistenceService refundPersistenceService;

    private final PayOrderNotificationService payOrderNotificationService;

    private final AlipayProperties properties;

    @Scheduled(fixedDelayString = "${ticket.pay.alipay.query-interval-ms:60000}",
            initialDelayString = "${ticket.pay.alipay.query-initial-delay-ms:60000}")
    public void compensate() {
        if (!properties.isEnabled()) {
            return;
        }
        PaymentChannel channel;
        try {
            channel = paymentChannelRegistry.resolve(AlipayPaymentChannel.CHANNEL_CODE);
        } catch (RuntimeException e) {
            log.warn("支付宝渠道未成功装配，跳过支付查单补偿", e);
            return;
        }
        LocalDateTime now = LocalDateTime.now();
        LocalDateTime createdBefore = now.minusMinutes(Math.max(0L, properties.getQueryMinAgeMinutes()));
        LocalDateTime createdAfter = now.minusHours(Math.max(1L, properties.getQueryMaxAgeHours()));
        List<PayBill> candidates = payBillRepository.findAlipayQueryCandidates(now, createdAfter, createdBefore,
                Math.max(1, properties.getQueryBatchSize()));
        for (PayBill bill : candidates) {
            // 租约 30 秒：多实例只有一个能认领；实例异常退出时 30 秒后自动释放
            if (!payBillRepository.claimQuery(bill.getOutOrderNo(), now, now.plusSeconds(30))) {
                continue;
            }
            try {
                queryOne(channel, bill, now);
            } catch (RuntimeException e) {
                log.warn("支付宝查单失败，稍后重试 outOrderNo={} orderNumber={}",
                        bill.getOutOrderNo(), bill.getOrderNumber(), e);
                scheduleBackoff(bill, now);
            }
        }
    }

    private void queryOne(PaymentChannel channel, PayBill bill, LocalDateTime now) {
        PaymentQueryResult result = channel.query(bill);
        switch (result.status()) {
            case PAID -> confirmPaid(bill, result, now);
            case CLOSED -> stopQueries(bill, now, "支付宝交易已关闭");
            case NOT_FOUND, PENDING, UNKNOWN -> scheduleBackoff(bill, now);
        }
    }

    private void confirmPaid(PayBill bill, PaymentQueryResult result, LocalDateTime now) {
        if (bill.getAmount() == null || result.amount() == null
                || result.amount().compareTo(bill.getAmount()) != 0) {
            log.error("支付宝查单金额与本地支付单不一致，停止自动确认并等待人工核对 outOrderNo={} local={} alipay={}",
                    bill.getOutOrderNo(), bill.getAmount(), result.amount());
            stopQueries(bill, now, "金额不一致");
            return;
        }
        String tradeNumber = result.tradeNumber() == null || result.tradeNumber().isBlank()
                ? "ALIPAY-" + bill.getOutOrderNo()
                : result.tradeNumber();
        LocalDateTime payTime = result.paidTime() == null ? now : result.paidTime();
        // 已通过回调/其他实例确认时 CAS 返回 false，但后续通知仍需幂等投递
        boolean confirmed = refundPersistenceService.confirmPayment(bill, tradeNumber, payTime);
        stopQueries(bill, now, confirmed ? "查单确认支付成功" : "支付单已处理");
        // 改签差价单只由交易核心轮询；不能 enqueue/deliver 原订单 PAID 通知
        if (bill.isOrderBill()) {
            payOrderNotificationService.deliver(bill.getOrderNumber(), PayOrderNotificationService.PAID);
        }
    }

    private void stopQueries(PayBill bill, LocalDateTime now, String reason) {
        log.info("停止支付宝支付单查单补偿 outOrderNo={} reason={}", bill.getOutOrderNo(), reason);
        // 推到最大账龄窗口之外，候选查询不会再选中它
        payBillRepository.scheduleNextQuery(bill.getOutOrderNo(),
                now.plusHours(Math.max(1L, properties.getQueryMaxAgeHours()) + 1));
    }

    private void scheduleBackoff(PayBill bill, LocalDateTime now) {
        int attempts = Math.max(1, (bill.getQueryCount() == null ? 0 : bill.getQueryCount()) + 1);
        long base = Math.max(1L, properties.getQueryBaseBackoffMinutes());
        long cap = Math.max(base, properties.getQueryMaxBackoffMinutes());
        long delay = base;
        for (int i = 1; i < Math.min(attempts, 30); i++) {
            delay = Math.min(cap, delay * 2);
            if (delay >= cap) {
                break;
            }
        }
        payBillRepository.scheduleNextQuery(bill.getOutOrderNo(), now.plusMinutes(Math.min(delay, cap)));
    }
}
