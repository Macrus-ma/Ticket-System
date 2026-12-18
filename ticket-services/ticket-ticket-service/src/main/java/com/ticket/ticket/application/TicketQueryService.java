package com.ticket.ticket.application;

import com.ticket.common.core.api.PageResult;
import com.ticket.common.core.api.ResultCode;
import com.ticket.common.core.exception.BusinessException;
import com.ticket.ticket.domain.model.Ticket;
import com.ticket.ticket.domain.repository.TicketRepository;
import org.springframework.stereotype.Service;

/**
 * 我的票夹查询。所有详情/二维码接口都校验票归属，禁止通过票码遍历他人电子票。
 */
@Service
public class TicketQueryService {

    private static final int MAX_PAGE_SIZE = 100;

    private final TicketRepository tickets;

    public TicketQueryService(TicketRepository tickets) {
        this.tickets = tickets;
    }

    public PageResult<Ticket> listMine(Long userId, Integer status, int page, int size) {
        if (status != null && (status < Ticket.STATUS_VALID || status > Ticket.STATUS_CHANGING)) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "电子票状态参数不合法");
        }
        int safePage = Math.max(1, page);
        int safeSize = Math.min(Math.max(1, size), MAX_PAGE_SIZE);
        return tickets.pageByUser(userId, status, safePage, safeSize);
    }

    public Ticket getOwned(String ticketCode, Long userId) {
        Ticket ticket = tickets.findByTicketCode(ticketCode).
                orElseThrow(() -> new BusinessException(ResultCode.TICKET_NOT_FOUND));
        if (!ticket.userId().equals(userId)) {
            throw new BusinessException(ResultCode.FORBIDDEN, "无权查看他人的电子票");
        }
        return ticket;
    }

    public boolean hasTickets(String orderNumber) {
        return !tickets.findByOrderNumber(orderNumber).isEmpty();
    }
}
