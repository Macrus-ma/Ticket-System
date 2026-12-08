package com.ticket.pay.infrastructure.persistence;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.ticket.api.pay.enums.PayStatus;
import com.ticket.common.core.util.SnowflakeIdGenerator;
import com.ticket.pay.domain.model.PayBill;
import com.ticket.pay.domain.repository.PayBillRepository;
import com.ticket.pay.infrastructure.persistence.mapper.PayBillMapper;
import com.ticket.pay.infrastructure.persistence.po.PayBillPO;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;

/**
 * 支付单仓储实现，PO 与领域模型在这里转换。
 */
@Repository
public class PayBillRepositoryImpl implements PayBillRepository {

    private final PayBillMapper payBillMapper;

    public PayBillRepositoryImpl(PayBillMapper payBillMapper) {
        this.payBillMapper = payBillMapper;
    }

    @Override
    public void save(PayBill bill) {
        PayBillPO po = new PayBillPO();
        po.setId(SnowflakeIdGenerator.getInstance().nextId());
        po.setOutOrderNo(bill.getOutOrderNo());
        po.setOrderNumber(bill.getOrderNumber());
        po.setUserId(bill.getUserId());
        po.setAmount(bill.getAmount());
        po.setChannel(bill.getChannel());
        po.setStatus(bill.getStatus().getCode());
        po.setVersion(0);
        payBillMapper.insert(po);
        bill.setId(po.getId());
    }

    @Override
    public PayBill findByOutOrderNo(String outOrderNo) {
        PayBillPO po = payBillMapper.selectOne(new LambdaQueryWrapper<PayBillPO>()
                .eq(PayBillPO::getOutOrderNo, outOrderNo));
        return po == null ? null : toDomain(po);
    }

    @Override
    public PayBill findByOrderNumber(String orderNumber) {
        PayBillPO po = payBillMapper.selectOne(new LambdaQueryWrapper<PayBillPO>()
                .eq(PayBillPO::getOrderNumber, orderNumber)
                .orderByDesc(PayBillPO::getCreateTime)
                .last("LIMIT 1"));
        return po == null ? null : toDomain(po);
    }

    @Override
    public boolean markPaid(String outOrderNo, String tradeNumber, LocalDateTime payTime) {
        return payBillMapper.payByOutOrderNo(outOrderNo, tradeNumber, payTime) > 0;
    }

    @Override
    public boolean markRefunded(String outOrderNo) {
        return payBillMapper.refundByOutOrderNo(outOrderNo) > 0;
    }

    private PayBill toDomain(PayBillPO po) {
        PayBill bill = new PayBill();
        bill.setId(po.getId());
        bill.setOutOrderNo(po.getOutOrderNo());
        bill.setOrderNumber(po.getOrderNumber());
        bill.setUserId(po.getUserId());
        bill.setAmount(po.getAmount());
        bill.setChannel(po.getChannel());
        bill.setStatus(toStatus(po.getStatus()));
        bill.setTradeNumber(po.getTradeNumber());
        bill.setPayTime(po.getPayTime());
        bill.setCreateTime(po.getCreateTime());
        return bill;
    }

    /** ticket-api 的 PayStatus 没有 of(code) 方法，这里做一次受控映射，未知值直接报错避免脏数据被静默放过 */
    private PayStatus toStatus(Integer code) {
        for (PayStatus status : PayStatus.values()) {
            if (status.getCode() == code) {
                return status;
            }
        }
        throw new IllegalArgumentException("未知支付单状态：" + code);
    }
}
