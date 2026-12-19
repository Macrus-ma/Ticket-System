package com.ticket.ticket.infrastructure.persistence.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ticket.ticket.infrastructure.persistence.po.TicketVerifyLogPO;
import org.apache.ibatis.annotations.Mapper;

@Mapper
public interface TicketVerifyLogMapper extends BaseMapper<TicketVerifyLogPO> {
}
