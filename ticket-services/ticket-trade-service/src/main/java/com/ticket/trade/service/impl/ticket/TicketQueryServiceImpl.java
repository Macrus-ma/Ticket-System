package com.ticket.trade.service.impl.ticket;

import com.ticket.common.core.api.PageResult;
import com.ticket.common.core.api.ResultCode;
import com.ticket.common.core.exception.BusinessException;
import com.ticket.trade.entity.ticket.Ticket;
import com.ticket.trade.repository.ticket.QuotaRepository;
import com.ticket.trade.repository.ticket.TicketRepository;
import com.ticket.trade.service.ticket.TicketQueryService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

/**
 * 我的票夹查询。所有详情/二维码接口都校验票归属，禁止通过票码遍历他人电子票。
 */
@Service
@RequiredArgsConstructor
public class TicketQueryServiceImpl implements TicketQueryService {

    private static final int MAX_PAGE_SIZE = 100;

    private final TicketRepository ticketRepository;
    private final QuotaRepository quotaRepository;

    @Override
    public PageResult<Ticket> listMine(Long userId, Integer status, int page, int size) {
        if (status != null && (status < Ticket.STATUS_VALID || status > Ticket.STATUS_CHANGING)) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "电子票状态参数不合法");
        }
        int safePage = Math.max(1, page);
        int safeSize = Math.min(Math.max(1, size), MAX_PAGE_SIZE);
        return ticketRepository.pageByUser(userId, status, safePage, safeSize);
    }

    @Override
    public Ticket getOwned(String ticketCode, Long userId) {
        Ticket ticket = ticketRepository.findByTicketCode(ticketCode).
                orElseThrow(() -> new BusinessException(ResultCode.TICKET_NOT_FOUND));
        if (!ticket.getUserId().equals(userId)) {
            throw new BusinessException(ResultCode.FORBIDDEN, "无权查看他人的电子票");
        }
        return ticket;
    }

    @Override
    public boolean hasTickets(String orderNumber) {
        if (!ticketRepository.findByOrderNumber(orderNumber).isEmpty()) {
            return true;
        }
        // 旧整单退款入口只能处理无票务占位的历史订单，不能和异步出票或超时补偿并发。
        if (!quotaRepository.findByOrderNumber(orderNumber).isEmpty()) {
            throw new BusinessException(ResultCode.REFUND_FAILED, "订单正在出票或补偿，请稍后查询");
        }
        return false;
    }
}
