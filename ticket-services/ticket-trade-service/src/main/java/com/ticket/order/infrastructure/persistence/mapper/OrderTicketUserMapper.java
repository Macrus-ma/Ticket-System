package com.ticket.order.infrastructure.persistence.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ticket.order.infrastructure.persistence.po.OrderTicketUserPO;
import org.apache.ibatis.annotations.Mapper;

/**
 * 订单购票人快照 Mapper。
 */
@Mapper
public interface OrderTicketUserMapper extends BaseMapper<OrderTicketUserPO> {
}
