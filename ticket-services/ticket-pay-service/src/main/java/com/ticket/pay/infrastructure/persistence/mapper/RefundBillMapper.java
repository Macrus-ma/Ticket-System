package com.ticket.pay.infrastructure.persistence.mapper;

import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.ticket.pay.domain.model.RefundBill;
import com.ticket.pay.infrastructure.persistence.po.RefundBillPO;
import org.apache.ibatis.annotations.Mapper;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 退款单 Mapper。
 */
@Mapper
public interface RefundBillMapper extends BaseMapper<RefundBillPO> {

    default List<String> findDue(LocalDateTime now) {
        return selectObjs(Wrappers.<RefundBillPO>lambdaQuery().
                select(RefundBillPO::getOrderNumber).
                eq(RefundBillPO::getStatus, RefundBill.STATUS_PROCESSING).
                le(RefundBillPO::getNextAttemptAt, now).
                orderByAsc(RefundBillPO::getNextAttemptAt, RefundBillPO::getOrderNumber).
                last("LIMIT 100"));
    }

    default int claim(String orderNumber, LocalDateTime now, LocalDateTime next) {
        return update(forStatus(orderNumber, RefundBill.STATUS_PROCESSING).
                le(RefundBillPO::getNextAttemptAt, now).
                set(RefundBillPO::getNextAttemptAt, next));
    }

    default void confirmOrderSync(String orderNumber) {
        update(forStatus(orderNumber, RefundBill.STATUS_SUCCESS).
                set(RefundBillPO::getOrderSynchronized, true));
    }

    default int successByNumber(String orderNumber, LocalDateTime refundTime) {
        return update(forStatus(orderNumber, RefundBill.STATUS_PROCESSING).
                set(RefundBillPO::getStatus, RefundBill.STATUS_SUCCESS).
                set(RefundBillPO::getRefundTime, refundTime));
    }

    default int failByNumber(String orderNumber, String reason) {
        return update(forStatus(orderNumber, RefundBill.STATUS_PROCESSING).
                set(RefundBillPO::getStatus, RefundBill.STATUS_FAILED).
                set(RefundBillPO::getReason, reason));
    }

    private LambdaUpdateWrapper<RefundBillPO> forStatus(String orderNumber, int status) {
        return Wrappers.<RefundBillPO>lambdaUpdate().
                eq(RefundBillPO::getOrderNumber, orderNumber).
                eq(RefundBillPO::getStatus, status);
    }
}
