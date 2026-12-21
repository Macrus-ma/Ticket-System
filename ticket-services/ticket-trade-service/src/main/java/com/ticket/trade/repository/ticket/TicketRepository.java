package com.ticket.trade.repository.ticket;

import com.baomidou.mybatisplus.spring.service.IService;
import com.ticket.common.core.api.PageResult;
import com.ticket.trade.entity.ticket.Ticket;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

/**
 * 电子票仓储。
 */
public interface TicketRepository extends IService<Ticket> {

    List<Ticket> findByOrderNumber(String orderNumber);

    /** 出票幂等检查只判断是否已有票，避免加载整行电子票数据。 */
    boolean existsByOrderNumber(String orderNumber);

    Optional<Ticket> findByTicketCode(String ticketCode);

    PageResult<Ticket> pageByUser(Long userId, Integer status, int page, int size);

    /** 可入场 → 退款中，CAS 防止同一张票并发发起两笔退票 */
    boolean freezeForRefund(Long ticketId);

    /** 退款中 → 已退款；已退款时幂等返回 true */
    boolean markRefunded(Long ticketId, LocalDateTime refundedAt);

    /** 退款失败：退款中 → 可入场（仅当支付侧明确失败时调用） */
    boolean unfreezeRefund(Long ticketId);

    /** 可入场 → 改签中，CAS 防止同一张票并发发起改签/退票 */
    boolean beginChange(Long ticketId);

    /** 改签失败：改签中 → 可入场 */
    boolean revertChange(Long ticketId);

    /** 改签完成：改签中 → 可入场并替换场次/票档/座位快照，改签次数 +1；要求原改签次数为 0 */
    boolean completeChange(Ticket changedTicket);

    /** 可入场 → 已核销，CAS 抢占防止重复核销 */
    boolean markUsed(Long ticketId, LocalDateTime usedAt);

    /** 已核销 → 可入场并清空 usedAt，用于管理员撤销核销 */
    boolean revokeUsed(Long ticketId);
}
