package com.ticket.user.mapper.account;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ticket.user.entity.po.account.TicketUserPO;
import org.apache.ibatis.annotations.Mapper;

/**
 * 购票人 Mapper。
 */
@Mapper
public interface TicketUserMapper extends BaseMapper<TicketUserPO> {
}
