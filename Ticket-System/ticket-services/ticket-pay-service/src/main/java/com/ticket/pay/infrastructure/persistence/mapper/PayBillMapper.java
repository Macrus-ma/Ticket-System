package com.ticket.pay.infrastructure.persistence.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ticket.pay.infrastructure.persistence.po.PayBillPO;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDateTime;

/**
 * 支付单 Mapper。状态流转用 CAS，保证重复回调、并发退款不会重复扣减/重复退款。
 */
@Mapper
public interface PayBillMapper extends BaseMapper<PayBillPO> {

    @Update("UPDATE d_pay_bill SET status = 3, trade_number = #{tradeNumber}, pay_time = #{payTime}, "
            + "version = version + 1, update_time = NOW() "
            + "WHERE out_order_no = #{outOrderNo} AND status = 1 AND deleted = 0")
    int payByOutOrderNo(@Param("outOrderNo") String outOrderNo,
                        @Param("tradeNumber") String tradeNumber,
                        @Param("payTime") LocalDateTime payTime);

    @Update("UPDATE d_pay_bill SET status = 4, version = version + 1, update_time = NOW() "
            + "WHERE out_order_no = #{outOrderNo} AND status = 3 AND deleted = 0")
    int refundByOutOrderNo(@Param("outOrderNo") String outOrderNo);
}
