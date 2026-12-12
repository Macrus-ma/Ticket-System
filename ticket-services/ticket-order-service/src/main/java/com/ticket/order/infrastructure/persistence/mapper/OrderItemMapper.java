package com.ticket.order.infrastructure.persistence.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ticket.order.infrastructure.persistence.po.OrderItemPO;
import org.apache.ibatis.annotations.Mapper;

/**
 * 订单票档明细 Mapper。
 */
@Mapper
public interface OrderItemMapper extends BaseMapper<OrderItemPO> {
}
