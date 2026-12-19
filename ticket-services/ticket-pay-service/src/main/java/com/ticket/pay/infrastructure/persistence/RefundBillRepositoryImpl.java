package com.ticket.pay.infrastructure.persistence;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.ticket.common.core.util.SnowflakeIdGenerator;
import com.ticket.pay.domain.model.RefundBill;
import com.ticket.pay.domain.repository.RefundBillRepository;
import com.ticket.pay.infrastructure.persistence.converter.RefundBillConverter;
import com.ticket.pay.infrastructure.persistence.mapper.RefundBillMapper;
import com.ticket.pay.infrastructure.persistence.po.RefundBillPO;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

/**
 * 退款单仓储实现。同一订单允许多张退款单，业务号 out_order_no 唯一。
 */
@Repository
@RequiredArgsConstructor
public class RefundBillRepositoryImpl implements RefundBillRepository {

    private final RefundBillMapper refundBillMapper;
    private final RefundBillConverter refundBillConverter;

    @Override
    public void save(RefundBill refundBill) {
        RefundBillPO po = refundBillConverter.toPO(refundBill);
        po.setId(SnowflakeIdGenerator.getInstance().nextId());
        po.setNextAttemptAt(LocalDateTime.now());
        if (po.getRefundScene() == null) {
            po.setRefundScene(RefundBill.SCENE_LEGACY);
        }
        refundBillMapper.insert(po);
        refundBill.setId(po.getId());
    }

    @Override
    public Optional<RefundBill> findByOutOrderNo(String outOrderNo) {
        return Optional.ofNullable(refundBillMapper.selectOne(Wrappers.<RefundBillPO>lambdaQuery().
                eq(RefundBillPO::getOutOrderNo, outOrderNo))).map(refundBillConverter::toDomain);
    }

    @Override
    public Optional<RefundBill> findByOrderNumber(String orderNumber) {
        List<RefundBillPO> rows = refundBillMapper.selectList(Wrappers.<RefundBillPO>lambdaQuery().
                eq(RefundBillPO::getOrderNumber, orderNumber).
                eq(RefundBillPO::getAggregateFlag, 0).
                orderByAsc(RefundBillPO::getId).
                last("LIMIT 1"));
        return rows.isEmpty() ? Optional.empty() : Optional.of(refundBillConverter.toDomain(rows.getFirst()));
    }

    @Override
    public List<RefundBill> listByOrderNumber(String orderNumber) {
        return refundBillMapper.selectList(Wrappers.<RefundBillPO>lambdaQuery().
                        eq(RefundBillPO::getOrderNumber, orderNumber).
                        orderByAsc(RefundBillPO::getId)).
                stream().
                map(refundBillConverter::toDomain).
                toList();
    }

    @Override
    public List<RefundBill> findByCreatedBetween(LocalDateTime from, LocalDateTime to, int limit) {
        int safeLimit = Math.max(1, Math.min(limit, 10000));
        return refundBillMapper.selectList(Wrappers.<RefundBillPO>lambdaQuery().
                        ge(RefundBillPO::getCreateTime, from).
                        lt(RefundBillPO::getCreateTime, to).
                        eq(RefundBillPO::getAggregateFlag, 0).
                        orderByAsc(RefundBillPO::getCreateTime, RefundBillPO::getId).
                        last("LIMIT " + safeLimit)).stream().
                map(refundBillConverter::toDomain).
                toList();
    }

    @Override
    public BigDecimal sumActiveAmountByOrderNumber(String orderNumber) {
        BigDecimal sum = refundBillMapper.sumActiveAmountByOrderNumber(orderNumber);
        return sum == null ? BigDecimal.ZERO : sum;
    }

    @Override
    public boolean markSuccess(String outOrderNo, LocalDateTime refundTime) {
        return refundBillMapper.successByOutOrderNo(outOrderNo, refundTime) > 0;
    }

    @Override
    public boolean markFailed(String outOrderNo, String reason) {
        return refundBillMapper.failByOutOrderNo(outOrderNo, reason) > 0;
    }
}
