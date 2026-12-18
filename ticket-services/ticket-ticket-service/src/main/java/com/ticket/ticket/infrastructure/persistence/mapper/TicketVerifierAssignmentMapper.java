package com.ticket.ticket.infrastructure.persistence.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ticket.ticket.infrastructure.persistence.po.TicketVerifierAssignmentPO;
import org.apache.ibatis.annotations.Mapper;

@Mapper
public interface TicketVerifierAssignmentMapper extends BaseMapper<TicketVerifierAssignmentPO> {
}
