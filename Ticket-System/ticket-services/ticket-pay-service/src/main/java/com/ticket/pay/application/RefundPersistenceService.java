package com.ticket.pay.application;

import com.ticket.common.core.api.ResultCode;
import com.ticket.common.core.exception.BusinessException;
import com.ticket.pay.domain.model.PayBill;
import com.ticket.pay.domain.model.RefundBill;
import com.ticket.pay.domain.repository.PayBillRepository;
import com.ticket.pay.domain.repository.RefundBillRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 退款落库事务边界：插入退款单与 CAS 关闭支付单必须同事务，
 * 否则可能出现“支付单已标记退款但退款单没落库”的丢单。
 * 渠道退款调用放在事务外，避免长事务里做外部网络调用。
 */
@Service
public class RefundPersistenceService {

    private static final String REFUND_NO_PREFIX = "R";

    private final PayBillRepository payBillRepository;
    private final RefundBillRepository refundBillRepository;

    public RefundPersistenceService(PayBillRepository payBillRepository, RefundBillRepository refundBillRepository) {
        this.payBillRepository = payBillRepository;
        this.refundBillRepository = refundBillRepository;
    }

    @Transactional(rollbackFor = Exception.class)
    public RefundBill createInProgress(PayBill payBill, BigDecimal amount, String reason) {
        RefundBill refundBill = new RefundBill();
        refundBill.setOutOrderNo(REFUND_NO_PREFIX + payBill.getOrderNumber());
        refundBill.setPayBillId(payBill.getId());
        refundBill.setOrderNumber(payBill.getOrderNumber());
        refundBill.setAmount(amount);
        refundBill.setStatus(RefundBill.STATUS_PROCESSING);
        refundBill.setReason(reason == null ? "" : reason);
        refundBillRepository.save(refundBill);

        if (!payBillRepository.markRefunded(payBill.getOutOrderNo())) {
            // 抛异常触发回滚，退款单不会留下脏数据
            throw new BusinessException(ResultCode.REFUND_FAILED, "支付单状态已变化，无法退款");
        }
        return refundBill;
    }

    @Transactional(rollbackFor = Exception.class)
    public void markSuccess(Long refundBillId, LocalDateTime refundTime) {
        refundBillRepository.markSuccess(refundBillId, refundTime);
    }

    @Transactional(rollbackFor = Exception.class)
    public void markFailed(Long refundBillId, String reason) {
        refundBillRepository.markFailed(refundBillId, reason);
    }
}
