package com.ticket.trade.mapper.order;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.ticket.trade.entity.order.OrderRefundLedger;
import org.apache.ibatis.annotations.Mapper;

import java.util.Optional;

@Mapper
public interface OrderRefundLedgerMapper extends BaseMapper<OrderRefundLedger> {

    default Optional<OrderRefundLedger> findByTicketRefundNo(String orderNumber, String ticketRefundNo) {
        return Optional.ofNullable(selectOne(Wrappers.<OrderRefundLedger>lambdaQuery().
                eq(OrderRefundLedger::getOrderNumber, orderNumber).
                eq(OrderRefundLedger::getTicketRefundNo, ticketRefundNo)));
    }
}
