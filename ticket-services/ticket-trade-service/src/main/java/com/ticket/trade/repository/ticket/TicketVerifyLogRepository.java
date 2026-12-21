package com.ticket.trade.repository.ticket;

import com.baomidou.mybatisplus.spring.service.IService;
import com.ticket.common.core.api.PageResult;
import com.ticket.trade.entity.ticket.TicketVerifyLog;

import java.util.Optional;

public interface TicketVerifyLogRepository extends IService<TicketVerifyLog> {

    Optional<TicketVerifyLog> findLatestSuccessVerify(Long ticketId);

    PageResult<TicketVerifyLog> page(String ticketCode, String result, Long operatorId, int page, int size);
}
