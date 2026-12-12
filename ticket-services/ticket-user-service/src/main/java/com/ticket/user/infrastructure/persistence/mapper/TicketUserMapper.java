package com.ticket.user.infrastructure.persistence.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ticket.user.infrastructure.persistence.po.TicketUserPO;
import org.apache.ibatis.annotations.Mapper;

/**
 * 购票人 Mapper。
 */
@Mapper
public interface TicketUserMapper extends BaseMapper<TicketUserPO> {
}
