package com.ticket.trade.mapper.order;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ticket.trade.entity.order.OrderItem;
import org.apache.ibatis.annotations.Mapper;

/**
 * 订单票档明细 Mapper。
 */
@Mapper
public interface OrderItemMapper extends BaseMapper<OrderItem> {
}
