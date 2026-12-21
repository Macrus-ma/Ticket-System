package com.ticket.pay.mapper;

import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.ticket.pay.entity.RefundBill;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 退款单 Mapper。退款单业务号 out_order_no 唯一，是部分退款/重试的幂等主键。
 */
@Mapper
public interface RefundBillMapper extends BaseMapper<RefundBill> {

    default List<String> findDue(LocalDateTime now) {
        return selectObjs(Wrappers.<RefundBill>lambdaQuery().
                select(RefundBill::getOutOrderNo).
                eq(RefundBill::getStatus, RefundBill.STATUS_PROCESSING).
                eq(RefundBill::getAggregateFlag, 0).
                le(RefundBill::getNextAttemptAt, now).
                orderByAsc(RefundBill::getNextAttemptAt, RefundBill::getOutOrderNo).
                last("LIMIT 100"));
    }

    default int claim(String outOrderNo, LocalDateTime now, LocalDateTime next) {
        return update(forStatus(outOrderNo, RefundBill.STATUS_PROCESSING).
                le(RefundBill::getNextAttemptAt, now).
                set(RefundBill::getNextAttemptAt, next));
    }

    default void confirmOrderSync(String orderNumber) {
        update(Wrappers.<RefundBill>lambdaUpdate().
                eq(RefundBill::getOrderNumber, orderNumber).
                eq(RefundBill::getStatus, RefundBill.STATUS_SUCCESS).
                set(RefundBill::isOrderSynchronized, true));
    }

    default int successByOutOrderNo(String outOrderNo, LocalDateTime refundTime) {
        return update(forStatus(outOrderNo, RefundBill.STATUS_PROCESSING).
                set(RefundBill::getStatus, RefundBill.STATUS_SUCCESS).
                set(RefundBill::getRefundTime, refundTime));
    }

    default int failByOutOrderNo(String outOrderNo, String reason) {
        return update(forStatus(outOrderNo, RefundBill.STATUS_PROCESSING).
                set(RefundBill::getStatus, RefundBill.STATUS_FAILED).
                set(RefundBill::getFailReason, reason));
    }

    /** 计算订单处理中与已成功的退款金额，用于累计退款不超过实付的校验 */
    @Select("""
            SELECT COALESCE(SUM(amount), 0) FROM d_refund_bill
            WHERE order_number = #{orderNumber} AND status IN (1, 2) AND aggregate_flag = 0 AND deleted = 0
            """)
    BigDecimal sumActiveAmountByOrderNumber(@Param("orderNumber") String orderNumber);

    private LambdaUpdateWrapper<RefundBill> forStatus(String outOrderNo, int status) {
        return Wrappers.<RefundBill>lambdaUpdate().
                eq(RefundBill::getOutOrderNo, outOrderNo).
                eq(RefundBill::getStatus, status);
    }
}
