package com.ticket.trade.mapper.order;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ticket.trade.entity.order.OrderTicketUser;
import org.apache.ibatis.annotations.Mapper;

/**
 * 订单购票人快照 Mapper。
 */
@Mapper
public interface OrderTicketUserMapper extends BaseMapper<OrderTicketUser> {
}
