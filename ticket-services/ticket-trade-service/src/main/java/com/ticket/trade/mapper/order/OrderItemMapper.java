package com.ticket.trade.mapper.order;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.ticket.trade.entity.order.OrderItem;
import org.apache.ibatis.annotations.Mapper;

import java.util.List;

/**
 * 订单票档明细 Mapper。
 */
@Mapper
public interface OrderItemMapper extends BaseMapper<OrderItem> {

    default List<OrderItem> quantities(List<String> numbers) {
        return selectList(Wrappers.<OrderItem>lambdaQuery().
                select(OrderItem::getOrderNumber, OrderItem::getQuantity).
                in(OrderItem::getOrderNumber, numbers));
    }
}
