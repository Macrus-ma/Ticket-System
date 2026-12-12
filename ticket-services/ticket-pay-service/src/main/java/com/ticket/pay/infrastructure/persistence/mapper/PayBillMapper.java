package com.ticket.pay.infrastructure.persistence.mapper;

import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.ticket.api.pay.enums.PayStatus;
import com.ticket.pay.infrastructure.persistence.po.PayBillPO;
import org.apache.ibatis.annotations.Mapper;

import java.time.LocalDateTime;

/**
 * 支付单 Mapper。状态流转用 CAS，保证重复回调、并发退款不会重复扣减/重复退款。
 */
@Mapper
public interface PayBillMapper extends BaseMapper<PayBillPO> {

    default int payByOutOrderNo(String outOrderNo, String tradeNumber, LocalDateTime payTime) {
        return update(transition(outOrderNo, PayStatus.NO_PAY, PayStatus.PAID)
                .set(PayBillPO::getTradeNumber, tradeNumber)
                .set(PayBillPO::getPayTime, payTime));
    }

    default int refundByOutOrderNo(String outOrderNo) {
        return update(transition(outOrderNo, PayStatus.PAID, PayStatus.REFUNDED));
    }

    private LambdaUpdateWrapper<PayBillPO> transition(String outOrderNo, PayStatus expected, PayStatus target) {
        return Wrappers.<PayBillPO>lambdaUpdate()
                .eq(PayBillPO::getOutOrderNo, outOrderNo)
                .eq(PayBillPO::getStatus, expected.getCode())
                .set(PayBillPO::getStatus, target.getCode())
                .setIncrBy(PayBillPO::getVersion, 1);
    }
}
