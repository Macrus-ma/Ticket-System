package com.ticket.pay.infrastructure.persistence;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.ticket.common.core.util.SnowflakeIdGenerator;
import com.ticket.pay.domain.model.PayBill;
import com.ticket.pay.domain.repository.PayBillRepository;
import com.ticket.pay.infrastructure.persistence.converter.PayBillConverter;
import com.ticket.pay.infrastructure.persistence.mapper.PayBillMapper;
import com.ticket.pay.infrastructure.persistence.po.PayBillPO;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.Optional;

/**
 * 支付单仓储实现。
 */
@Repository
public class PayBillRepositoryImpl implements PayBillRepository {

    private final PayBillMapper payBillMapper;
    private final PayBillConverter payBillConverter;

    public PayBillRepositoryImpl(PayBillMapper payBillMapper, PayBillConverter payBillConverter) {
        this.payBillMapper = payBillMapper;
        this.payBillConverter = payBillConverter;
    }

    @Override
    public void save(PayBill bill) {
        PayBillPO po = payBillConverter.toPO(bill);
        po.setId(SnowflakeIdGenerator.getInstance().nextId());
        payBillMapper.insert(po);
        bill.setId(po.getId());
    }

    @Override
    public Optional<PayBill> findByOutOrderNo(String outOrderNo) {
        PayBillPO po = payBillMapper.selectOne(new LambdaQueryWrapper<PayBillPO>().
                eq(PayBillPO::getOutOrderNo, outOrderNo));
        return Optional.ofNullable(payBillConverter.toDomain(po));
    }

    @Override
    public Optional<PayBill> findByOrderNumber(String orderNumber) {
        PayBillPO po = payBillMapper.selectOne(new LambdaQueryWrapper<PayBillPO>().
                eq(PayBillPO::getOrderNumber, orderNumber).
                orderByDesc(PayBillPO::getCreateTime).
                last("LIMIT 1"));
        return Optional.ofNullable(payBillConverter.toDomain(po));
    }

    @Override
    public Optional<PayBill> lockByOutOrderNo(String outOrderNo) {
        return Optional.ofNullable(payBillMapper.lockByOutOrderNo(outOrderNo)).
                map(payBillConverter::toDomain);
    }

    @Override
    public boolean markPaid(String outOrderNo, String tradeNumber, LocalDateTime payTime) {
        return payBillMapper.payByOutOrderNo(outOrderNo, tradeNumber, payTime) > 0;
    }

    @Override
    public boolean markRefunded(String outOrderNo) {
        return payBillMapper.refundByOutOrderNo(outOrderNo) > 0;
    }
}
