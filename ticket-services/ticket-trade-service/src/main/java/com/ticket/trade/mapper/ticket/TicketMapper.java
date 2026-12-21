package com.ticket.trade.mapper.ticket;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.ticket.trade.entity.ticket.Ticket;
import org.apache.ibatis.annotations.Mapper;

import java.util.List;

@Mapper
public interface TicketMapper extends BaseMapper<Ticket> {

    default List<String> issuedOrderNumbers(List<String> numbers) {
        return selectObjs(Wrappers.<Ticket>lambdaQuery().
                select(Ticket::getOrderNumber).
                in(Ticket::getOrderNumber, numbers));
    }
}
