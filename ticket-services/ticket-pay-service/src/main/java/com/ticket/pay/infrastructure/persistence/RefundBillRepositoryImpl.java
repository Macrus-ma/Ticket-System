package com.ticket.pay.infrastructure.persistence;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.ticket.common.core.util.SnowflakeIdGenerator;
import com.ticket.pay.domain.model.RefundBill;
import com.ticket.pay.domain.repository.RefundBillRepository;
import com.ticket.pay.infrastructure.persistence.converter.RefundBillConverter;
import com.ticket.pay.infrastructure.persistence.mapper.RefundBillMapper;
import com.ticket.pay.infrastructure.persistence.po.RefundBillPO;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.Optional;

/**
 * 退款单仓储实现。
 */
@Repository
public class RefundBillRepositoryImpl implements RefundBillRepository {

    private final RefundBillMapper refundBillMapper;
    private final RefundBillConverter refundBillConverter;

    public RefundBillRepositoryImpl(RefundBillMapper refundBillMapper, RefundBillConverter refundBillConverter) {
        this.refundBillMapper = refundBillMapper;
        this.refundBillConverter = refundBillConverter;
    }

    @Override
    public void save(RefundBill refundBill) {
        RefundBillPO po = refundBillConverter.toPO(refundBill);
        po.setId(SnowflakeIdGenerator.getInstance().nextId());
        po.setNextAttemptAt(LocalDateTime.now());
        refundBillMapper.insert(po);
        refundBill.setId(po.getId());
    }

    @Override
    public Optional<RefundBill> findByOrderNumber(String orderNumber) {
        RefundBillPO po = refundBillMapper.selectOne(new LambdaQueryWrapper<RefundBillPO>()
                .eq(RefundBillPO::getOrderNumber, orderNumber));
        return Optional.ofNullable(refundBillConverter.toDomain(po));
    }

    @Override
    public boolean markSuccess(String orderNumber, LocalDateTime refundTime) {
        return refundBillMapper.successByNumber(orderNumber, refundTime) > 0;
    }

    @Override
    public boolean markFailed(String orderNumber, String reason) {
        return refundBillMapper.failByNumber(orderNumber, reason) > 0;
    }
}
