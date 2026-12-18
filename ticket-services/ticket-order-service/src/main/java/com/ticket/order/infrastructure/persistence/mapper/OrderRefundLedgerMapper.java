package com.ticket.order.infrastructure.persistence.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ticket.order.infrastructure.persistence.po.OrderRefundLedgerPO;
import org.apache.ibatis.annotations.Mapper;

@Mapper
public interface OrderRefundLedgerMapper extends BaseMapper<OrderRefundLedgerPO> {
}
