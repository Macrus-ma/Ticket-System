package com.ticket.pay.repository.impl;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.spring.service.impl.ServiceImpl;
import com.ticket.pay.entity.RefundBill;
import com.ticket.pay.mapper.RefundBillMapper;
import com.ticket.pay.repository.RefundBillRepository;
import org.springframework.stereotype.Repository;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

/**
 * 退款单仓储实现。同一订单允许多张退款单，业务号 out_order_no 唯一。
 */
@Repository
public class RefundBillRepositoryImpl extends ServiceImpl<RefundBillMapper, RefundBill>
        implements RefundBillRepository {

    @Override
    public Optional<RefundBill> findByOutOrderNo(String outOrderNo) {
        return Optional.ofNullable(baseMapper.selectOne(Wrappers.<RefundBill>lambdaQuery().
                eq(RefundBill::getOutOrderNo, outOrderNo)));
    }

    @Override
    public Optional<RefundBill> findByOrderNumber(String orderNumber) {
        List<RefundBill> rows = baseMapper.selectList(Wrappers.<RefundBill>lambdaQuery().
                eq(RefundBill::getOrderNumber, orderNumber).
                eq(RefundBill::getAggregateFlag, 0).
                orderByAsc(RefundBill::getId).
                last("LIMIT 1"));
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.getFirst());
    }

    @Override
    public List<RefundBill> listByOrderNumber(String orderNumber) {
        return baseMapper.selectList(Wrappers.<RefundBill>lambdaQuery().
                eq(RefundBill::getOrderNumber, orderNumber).
                orderByAsc(RefundBill::getId));
    }

    @Override
    public List<RefundBill> findByCreatedBetween(LocalDateTime from, LocalDateTime to, int limit) {
        int safeLimit = Math.max(1, Math.min(limit, 10000));
        return baseMapper.selectList(Wrappers.<RefundBill>lambdaQuery().
                ge(RefundBill::getCreateTime, from).
                lt(RefundBill::getCreateTime, to).
                eq(RefundBill::getAggregateFlag, 0).
                orderByAsc(RefundBill::getCreateTime, RefundBill::getId).
                last("LIMIT " + safeLimit));
    }

    @Override
    public BigDecimal sumActiveAmountByOrderNumber(String orderNumber) {
        BigDecimal sum = baseMapper.sumActiveAmountByOrderNumber(orderNumber);
        return sum == null ? BigDecimal.ZERO : sum;
    }

    @Override
    public boolean markSuccess(String outOrderNo, LocalDateTime refundTime) {
        return baseMapper.successByOutOrderNo(outOrderNo, refundTime) > 0;
    }

    @Override
    public boolean markFailed(String outOrderNo, String reason) {
        return baseMapper.failByOutOrderNo(outOrderNo, reason) > 0;
    }
}
