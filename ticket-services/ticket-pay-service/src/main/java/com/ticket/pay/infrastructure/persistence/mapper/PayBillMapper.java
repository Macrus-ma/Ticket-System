package com.ticket.pay.infrastructure.persistence.mapper;

import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.ticket.api.pay.enums.PayStatus;
import com.ticket.pay.infrastructure.persistence.po.PayBillPO;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 支付单 Mapper。状态流转用 CAS，保证重复回调、并发退款不会重复扣减/重复退款。
 */
@Mapper
public interface PayBillMapper extends BaseMapper<PayBillPO> {

    default int payByOutOrderNo(String outOrderNo, String tradeNumber, LocalDateTime payTime) {
        return update(transition(outOrderNo, PayStatus.NO_PAY, PayStatus.PAID).
                set(PayBillPO::getTradeNumber, tradeNumber).
                set(PayBillPO::getPayTime, payTime));
    }

    default int refundByOutOrderNo(String outOrderNo) {
        return update(transition(outOrderNo, PayStatus.PAID, PayStatus.REFUNDED));
    }

    /**
     * 行锁支付单，串行化同一订单的退款创建，保证多笔部分退款累计金额与并发幂等。
     * 必须手写 FOR UPDATE；只在退款创建事务内调用。
     */
    @Select("SELECT * FROM d_pay_bill WHERE out_order_no = #{outOrderNo} AND deleted = 0 FOR UPDATE")
    PayBillPO lockByOutOrderNo(@Param("outOrderNo") String outOrderNo);

    private LambdaUpdateWrapper<PayBillPO> transition(String outOrderNo, PayStatus expected, PayStatus target) {
        return Wrappers.<PayBillPO>lambdaUpdate().
                eq(PayBillPO::getOutOrderNo, outOrderNo).
                eq(PayBillPO::getStatus, expected.getCode()).
                set(PayBillPO::getStatus, target.getCode()).
                setIncrBy(PayBillPO::getVersion, 1);
    }

    default List<PayBillPO> findAlipayQueryCandidates(LocalDateTime now, LocalDateTime createdAfter,
                                                      LocalDateTime createdBefore, int limit) {
        int safeLimit = Math.max(1, Math.min(limit, 1000));
        return selectList(Wrappers.<PayBillPO>lambdaQuery().
                eq(PayBillPO::getChannel, "ALIPAY").
                eq(PayBillPO::getStatus, PayStatus.NO_PAY.getCode()).
                between(PayBillPO::getCreateTime, createdAfter, createdBefore).
                and(wrapper -> wrapper.isNull(PayBillPO::getNextQueryTime).
                        or().le(PayBillPO::getNextQueryTime, now)).
                orderByAsc(PayBillPO::getCreateTime).
                last("LIMIT " + safeLimit));
    }

    /** 仅当支付单仍为 NO_PAY 且下一查询时间已到时才更新租约，多实例下只有一个能认领成功。 */
    default boolean claimQuery(String outOrderNo, LocalDateTime now, LocalDateTime leaseUntil) {
        return update(Wrappers.<PayBillPO>lambdaUpdate().
                eq(PayBillPO::getOutOrderNo, outOrderNo).
                eq(PayBillPO::getChannel, "ALIPAY").
                eq(PayBillPO::getStatus, PayStatus.NO_PAY.getCode()).
                and(wrapper -> wrapper.isNull(PayBillPO::getNextQueryTime).
                        or().le(PayBillPO::getNextQueryTime, now)).
                set(PayBillPO::getNextQueryTime, leaseUntil).
                setIncrBy(PayBillPO::getQueryCount, 1)) > 0;
    }

    default void scheduleNextQuery(String outOrderNo, LocalDateTime nextQueryTime) {
        update(Wrappers.<PayBillPO>lambdaUpdate().
                eq(PayBillPO::getOutOrderNo, outOrderNo).
                set(PayBillPO::getNextQueryTime, nextQueryTime));
    }
}
