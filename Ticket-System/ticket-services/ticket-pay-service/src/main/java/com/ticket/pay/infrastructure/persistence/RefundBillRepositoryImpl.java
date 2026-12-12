package com.ticket.pay.infrastructure.persistence;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.ticket.common.core.util.SnowflakeIdGenerator;
import com.ticket.pay.domain.model.RefundBill;
import com.ticket.pay.domain.repository.RefundBillRepository;
import com.ticket.pay.infrastructure.persistence.mapper.RefundBillMapper;
import com.ticket.pay.infrastructure.persistence.po.RefundBillPO;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;

/**
 * 退款单仓储实现。
 */
@Repository
public class RefundBillRepositoryImpl implements RefundBillRepository {

    private final RefundBillMapper refundBillMapper;

    public RefundBillRepositoryImpl(RefundBillMapper refundBillMapper) {
        this.refundBillMapper = refundBillMapper;
    }

    @Override
    public void save(RefundBill refundBill) {
        RefundBillPO po = new RefundBillPO();
        po.setId(SnowflakeIdGenerator.getInstance().nextId());
        po.setOutOrderNo(refundBill.getOutOrderNo());
        po.setPayBillId(refundBill.getPayBillId());
        po.setOrderNumber(refundBill.getOrderNumber());
        po.setAmount(refundBill.getAmount());
        po.setStatus(refundBill.getStatus());
        po.setNextAttemptAt(LocalDateTime.now());
        po.setReason(refundBill.getReason() == null ? "" : refundBill.getReason());
        refundBillMapper.insert(po);
        refundBill.setId(po.getId());
    }

    @Override
    public RefundBill findByOrderNumber(String orderNumber) {
        RefundBillPO po = refundBillMapper.selectOne(new LambdaQueryWrapper<RefundBillPO>()
                .eq(RefundBillPO::getOrderNumber, orderNumber));
        return po == null ? null : toDomain(po);
    }

    @Override
    public boolean markSuccess(String orderNumber, LocalDateTime refundTime) {
        return refundBillMapper.successByNumber(orderNumber, refundTime) > 0;
    }

    @Override
    public boolean markFailed(String orderNumber, String reason) {
        return refundBillMapper.failByNumber(orderNumber, reason) > 0;
    }

    private RefundBill toDomain(RefundBillPO po) {
        RefundBill bill = new RefundBill();
        bill.setId(po.getId());
        bill.setOutOrderNo(po.getOutOrderNo());
        bill.setPayBillId(po.getPayBillId());
        bill.setOrderNumber(po.getOrderNumber());
        bill.setAmount(po.getAmount());
        bill.setStatus(po.getStatus());
        bill.setReason(po.getReason());
        bill.setRefundTime(po.getRefundTime());
        bill.setOrderSynchronized(Boolean.TRUE.equals(po.getOrderSynchronized()));
        bill.setCreateTime(po.getCreateTime());
        return bill;
    }
}
