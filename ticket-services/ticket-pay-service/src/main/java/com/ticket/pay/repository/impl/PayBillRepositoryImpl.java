package com.ticket.pay.repository.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.spring.service.impl.ServiceImpl;
import com.ticket.api.pay.enums.PayStatus;
import com.ticket.pay.entity.PayBill;
import com.ticket.pay.mapper.PayBillMapper;
import com.ticket.pay.repository.PayBillRepository;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

/**
 * 支付单仓储实现。
 */
@Repository
public class PayBillRepositoryImpl extends ServiceImpl<PayBillMapper, PayBill> implements PayBillRepository {

    @Override
    public Optional<PayBill> findByOutOrderNo(String outOrderNo) {
        PayBill bill = baseMapper.selectOne(new LambdaQueryWrapper<PayBill>().
                eq(PayBill::getOutOrderNo, outOrderNo));
        return Optional.ofNullable(bill);
    }

    @Override
    public Optional<PayBill> findByOrderNumber(String orderNumber) {
        PayBill bill = baseMapper.selectOne(new LambdaQueryWrapper<PayBill>().
                eq(PayBill::getBizType, PayBill.BIZ_ORDER).
                eq(PayBill::getOrderNumber, orderNumber).
                orderByDesc(PayBill::getCreateTime).
                last("LIMIT 1"));
        return Optional.ofNullable(bill);
    }

    @Override
    public List<PayBill> findPaidByOrderNumber(String orderNumber) {
        return baseMapper.selectList(Wrappers.<PayBill>lambdaQuery().
                eq(PayBill::getOrderNumber, orderNumber).
                in(PayBill::getBizType, PayBill.BIZ_ORDER, PayBill.BIZ_CHANGE_DIFF).
                eq(PayBill::getStatus, PayStatus.PAID.getCode()).
                orderByAsc(PayBill::getId));
    }

    @Override
    public List<PayBill> findByChannelCreatedBetween(String channel, LocalDateTime from, LocalDateTime to, int limit) {
        int safeLimit = Math.max(1, Math.min(limit, 10000));
        return baseMapper.selectList(Wrappers.<PayBill>lambdaQuery().
                eq(PayBill::getChannel, channel).
                ge(PayBill::getCreateTime, from).
                lt(PayBill::getCreateTime, to).
                orderByAsc(PayBill::getCreateTime, PayBill::getId).
                last("LIMIT " + safeLimit));
    }

    @Override
    public Optional<PayBill> lockByOutOrderNo(String outOrderNo) {
        return Optional.ofNullable(baseMapper.lockByOutOrderNo(outOrderNo));
    }

    @Override
    public boolean markPaid(String outOrderNo, String tradeNumber, LocalDateTime payTime) {
        return baseMapper.payByOutOrderNo(outOrderNo, tradeNumber, payTime) > 0;
    }

    @Override
    public boolean markRefunded(String outOrderNo) {
        return baseMapper.refundByOutOrderNo(outOrderNo) > 0;
    }

    @Override
    public List<PayBill> findAlipayQueryCandidates(LocalDateTime now, LocalDateTime createdAfter,
                                                   LocalDateTime createdBefore, int limit) {
        return baseMapper.findAlipayQueryCandidates(now, createdAfter, createdBefore, limit);
    }

    @Override
    public boolean claimQuery(String outOrderNo, LocalDateTime now, LocalDateTime leaseUntil) {
        return baseMapper.claimQuery(outOrderNo, now, leaseUntil);
    }

    @Override
    public void scheduleNextQuery(String outOrderNo, LocalDateTime nextQueryTime) {
        baseMapper.scheduleNextQuery(outOrderNo, nextQueryTime);
    }
}
