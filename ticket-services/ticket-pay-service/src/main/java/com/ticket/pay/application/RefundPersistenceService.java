package com.ticket.pay.application;

import com.ticket.api.pay.enums.PayStatus;
import com.ticket.common.core.api.ResultCode;
import com.ticket.common.core.exception.BusinessException;
import com.ticket.common.web.tracing.TaskTracing;
import com.ticket.pay.domain.model.PayBill;
import com.ticket.pay.domain.model.RefundBill;
import com.ticket.pay.domain.repository.PayBillRepository;
import com.ticket.pay.domain.repository.RefundBillRepository;
import com.ticket.pay.infrastructure.persistence.mapper.PayOrderNotificationMapper;
import com.ticket.pay.infrastructure.persistence.mapper.RefundBillMapper;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

@Service
public class RefundPersistenceService {

    private final PayBillRepository payments;
    private final RefundBillRepository refunds;
    private final PayOrderNotificationMapper notifications;
    private final RefundBillMapper mapper;
    private final TaskTracing tracing;

    public RefundPersistenceService(PayBillRepository payments, RefundBillRepository refunds,
                                    PayOrderNotificationMapper notifications, RefundBillMapper mapper, TaskTracing tracing) {
        this.payments = payments;
        this.refunds = refunds;
        this.notifications = notifications;
        this.mapper = mapper;
        this.tracing = tracing;
    }

    /**
     * 创建退款单。对支付单加行锁后检查幂等与累计金额，保证并发下同一请求号只建一张、
     * 多笔部分退款的累计处理中+成功金额不超过实付；旧的整单退款仍要求金额等于实付且无其他退款。
     */
    @Transactional
    public RefundBill createRefund(PayBill payment, String outOrderNo, String orderNumber, BigDecimal amount,
                                   String reason, int scene) {
        PayBill locked = payments.lockByOutOrderNo(payment.getOutOrderNo()).
                orElseThrow(() -> new BusinessException(ResultCode.REFUND_FAILED, "支付单不存在，无法退款"));
        Optional<RefundBill> existing = refunds.findByOutOrderNo(outOrderNo);
        if (existing.isPresent()) {
            return existing.get();
        }
        if (locked.getStatus() != PayStatus.PAID) {
            throw new BusinessException(ResultCode.REFUND_FAILED, "只有已支付的订单可以退款");
        }
        BigDecimal paid = locked.getAmount();
        if (scene == RefundBill.SCENE_LEGACY) {
            List<RefundBill> existingForOrder = refunds.listByOrderNumber(orderNumber);
            if (!existingForOrder.isEmpty()) {
                throw new BusinessException(ResultCode.REFUND_FAILED, "该订单已有退款记录，不能再次整单退款");
            }
            if (paid.signum() <= 0 || amount == null || paid.compareTo(amount) != 0) {
                throw new BusinessException(ResultCode.REFUND_FAILED, "仅支持整单全额退款");
            }
        } else if (scene == RefundBill.SCENE_TICKET) {
            if (amount == null || amount.signum() <= 0) {
                throw new BusinessException(ResultCode.PARAM_ERROR, "票级退款金额必须大于 0");
            }
            BigDecimal active = refunds.sumActiveAmountByOrderNumber(orderNumber);
            if (active.add(amount).compareTo(paid) > 0) {
                throw new BusinessException(ResultCode.REFUND_FAILED, "累计退款金额不能超过实付金额");
            }
        } else {
            throw new IllegalArgumentException("未知退款场景 " + scene);
        }
        RefundBill refund = new RefundBill();
        refund.setOutOrderNo(outOrderNo);
        refund.setPayBillId(locked.getId());
        refund.setOrderNumber(orderNumber);
        refund.setRefundScene(scene);
        refund.setAmount(amount);
        refund.setStatus(RefundBill.STATUS_PROCESSING);
        refund.setReason(reason == null ? "" : reason);
        try {
            refunds.save(refund);
            return refund;
        } catch (DuplicateKeyException e) {
            return refunds.findByOutOrderNo(outOrderNo).orElseThrow(() -> e);
        }
    }

    @Transactional
    public void confirmChannel(PayBill bill, RefundBill refund, LocalDateTime now) {
        if (!refunds.markSuccess(refund.getOutOrderNo(), now)) {
            return;
        }
        // 票级退款只回写支付退款单；旧整单退款才把支付单置为已退款并触发订单回写与整单库存释放
        if (refund.getRefundScene() == null || refund.getRefundScene() == RefundBill.SCENE_LEGACY) {
            if (bill.getStatus() != PayStatus.REFUNDED && !payments.markRefunded(bill.getOutOrderNo())) {
                throw new IllegalStateException("无法将支付单标记为已退款");
            }
            notifications.enqueue(bill.getOrderNumber(), PayOrderNotificationService.REFUNDED, now, tracing.capture());
        }
    }

    @Transactional
    public void acknowledgeRefund(String orderNumber) {
        mapper.confirmOrderSync(orderNumber);
        notifications.acknowledge(orderNumber, PayOrderNotificationService.REFUNDED);
    }

    @Transactional
    public boolean confirmPayment(PayBill bill, String tradeNumber, LocalDateTime now) {
        if (!payments.markPaid(bill.getOutOrderNo(), tradeNumber, now)) {
            return false;
        }
        notifications.enqueue(bill.getOrderNumber(), PayOrderNotificationService.PAID, now, tracing.capture());
        return true;
    }
}
