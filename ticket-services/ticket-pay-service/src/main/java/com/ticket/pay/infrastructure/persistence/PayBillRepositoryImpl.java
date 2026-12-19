package com.ticket.pay.infrastructure.persistence;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.ticket.api.pay.enums.PayStatus;
import com.ticket.common.core.util.SnowflakeIdGenerator;
import com.ticket.pay.domain.model.PayBill;
import com.ticket.pay.domain.repository.PayBillRepository;
import com.ticket.pay.infrastructure.persistence.converter.PayBillConverter;
import com.ticket.pay.infrastructure.persistence.mapper.PayBillMapper;
import com.ticket.pay.infrastructure.persistence.po.PayBillPO;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

/**
 * 支付单仓储实现。
 */
@Repository
@RequiredArgsConstructor
public class PayBillRepositoryImpl implements PayBillRepository {

    private final PayBillMapper payBillMapper;
    private final PayBillConverter payBillConverter;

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
                eq(PayBillPO::getBizType, PayBill.BIZ_ORDER).
                eq(PayBillPO::getOrderNumber, orderNumber).
                orderByDesc(PayBillPO::getCreateTime).
                last("LIMIT 1"));
        return Optional.ofNullable(payBillConverter.toDomain(po));
    }

    @Override
    public List<PayBill> findPaidByOrderNumber(String orderNumber) {
        return payBillMapper.selectList(Wrappers.<PayBillPO>lambdaQuery().
                        eq(PayBillPO::getOrderNumber, orderNumber).
                        in(PayBillPO::getBizType, PayBill.BIZ_ORDER, PayBill.BIZ_CHANGE_DIFF).
                        eq(PayBillPO::getStatus, PayStatus.PAID.getCode()).
                        orderByAsc(PayBillPO::getId)).
                stream().
                map(payBillConverter::toDomain).
                toList();
    }

    @Override
    public Optional<PayBill> findById(Long id) {
        return Optional.ofNullable(payBillMapper.selectById(id)).map(payBillConverter::toDomain);
    }

    @Override
    public List<PayBill> findByChannelCreatedBetween(String channel, LocalDateTime from, LocalDateTime to, int limit) {
        int safeLimit = Math.max(1, Math.min(limit, 10000));
        return payBillMapper.selectList(Wrappers.<PayBillPO>lambdaQuery().
                        eq(PayBillPO::getChannel, channel).
                        ge(PayBillPO::getCreateTime, from).
                        lt(PayBillPO::getCreateTime, to).
                        orderByAsc(PayBillPO::getCreateTime, PayBillPO::getId).
                        last("LIMIT " + safeLimit)).stream().
                map(payBillConverter::toDomain).
                toList();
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

    @Override
    public List<PayBill> findAlipayQueryCandidates(LocalDateTime now, LocalDateTime createdAfter,
                                                   LocalDateTime createdBefore, int limit) {
        int safeLimit = Math.max(1, Math.min(limit, 1000));
        return payBillMapper.selectList(Wrappers.<PayBillPO>lambdaQuery().
                        eq(PayBillPO::getChannel, "ALIPAY").
                        eq(PayBillPO::getStatus, com.ticket.api.pay.enums.PayStatus.NO_PAY.getCode()).
                        between(PayBillPO::getCreateTime, createdAfter, createdBefore).
                        and(wrapper -> wrapper.isNull(PayBillPO::getNextQueryTime).
                                or().le(PayBillPO::getNextQueryTime, now)).
                        orderByAsc(PayBillPO::getCreateTime).
                        last("LIMIT " + safeLimit)).stream().
                map(payBillConverter::toDomain).
                toList();
    }

    @Override
    public boolean claimQuery(String outOrderNo, LocalDateTime now, LocalDateTime leaseUntil) {
        return payBillMapper.claimQuery(outOrderNo, now, leaseUntil);
    }

    @Override
    public void scheduleNextQuery(String outOrderNo, LocalDateTime nextQueryTime) {
        payBillMapper.scheduleNextQuery(outOrderNo, nextQueryTime);
    }
}
