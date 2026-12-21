package com.ticket.trade.service.impl.ticket;

import com.ticket.api.ticket.event.OrderPaidEvent;
import com.ticket.api.ticket.event.OrderPaidTicket;
import com.ticket.trade.entity.ticket.QuotaHolder;
import com.ticket.trade.entity.ticket.Ticket;
import com.ticket.trade.entity.ticket.TicketRefund;
import com.ticket.trade.mapper.ticket.QuotaHolderMapper;
import com.ticket.trade.repository.ticket.QuotaRepository;
import com.ticket.trade.repository.ticket.TicketRefundRepository;
import com.ticket.trade.repository.ticket.TicketRepository;
import com.ticket.trade.rule.ticket.IdNumberHasher;
import com.ticket.trade.rule.ticket.TicketCodeGenerator;
import com.ticket.trade.service.impl.notification.NotificationOutboxService;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 支付成功后幂等出票：同一订单号已出票则直接返回；票与额度确认在同一本地事务提交。
 * 付费订单不能因为额度过期回收而拒绝出票，额度曾被回收时在出票事务内重新计入。
 */
@Service
@RequiredArgsConstructor
public class TicketIssuanceService {

    private static final Logger log = LoggerFactory.getLogger(TicketIssuanceService.class);

    private final TicketRepository ticketRepository;
    private final QuotaHolderMapper quotaHolderMapper;
    private final TicketRefundRepository ticketRefundRepository;
    private final QuotaRepository quotaRepository;
    private final NotificationOutboxService notificationOutboxService;

    @Transactional(rollbackFor = Exception.class)
    public boolean issue(OrderPaidEvent event) {
        validateEvent(event);
        String orderNumber = event.orderNumber();
        quotaHolderMapper.lockOrderHolders(orderNumber);
        // 自动退款即使重试耗尽也可能已在渠道成功，结果未核清前不能补发有效票。
        if (ticketRefundRepository.findByOrderNumberAndType(orderNumber, TicketRefund.TYPE_ISSUE_FAILURE).isPresent()) {
            return false;
        }
        int issued = ticketRepository.findByOrderNumber(orderNumber).size();
        if (issued == event.quantity()) {
            return true;
        }
        if (issued > 0) {
            throw new IllegalStateException("部分出票，需人工核对 orderNumber=" + orderNumber);
        }
        Map<Long, QuotaHolder> holders = quotaRepository.findByOrderNumber(orderNumber).stream().
                collect(Collectors.toMap(QuotaHolder::getTicketUserId, Function.identity(), (left, right) -> left));
        LocalDateTime now = LocalDateTime.now();
        for (OrderPaidTicket buyer : event.tickets()) {
            QuotaHolder holder = holders.get(buyer.ticketUserId());
            confirmQuota(orderNumber, holder);
            String holderName = holder != null ? holder.getHolderName() : nullToEmpty(buyer.name());
            Integer idType = holder != null ? holder.getIdType() : 1;
            String idLast4 = holder != null ? holder.getIdLast4()
                    : IdNumberHasher.last4(buyer.maskedIdNumber() == null ? "" : buyer.maskedIdNumber());
            String idHash = holder != null ? holder.getIdHash() : null;
            Ticket ticket = Ticket.builder().
                    ticketCode(TicketCodeGenerator.generate()).
                    orderNumber(orderNumber).
                    ticketUserId(buyer.ticketUserId()).
                    userId(event.userId()).
                    programId(event.programId()).
                    showTimeId(event.showTimeId()).
                    categoryId(event.categoryId()).
                    categoryName(event.categoryName()).
                    programTitle(event.programTitle()).
                    venueName(event.venueName()).
                    showTime(event.showTime()).
                    seatNo(buyer.seatNo()).
                    seatInfo(nullToEmpty(buyer.seatInfo())).
                    price(event.unitPrice()).
                    holderName(holderName).
                    idType(idType).
                    idLast4(idLast4).
                    idHash(idHash).
                    status(Ticket.STATUS_VALID).
                    changeCount(0).
                    issuedAt(now).
                    build();
            ticketRepository.save(ticket);
        }
        notificationOutboxService.appendTicketIssued(event);
        log.info("支付成功出票完成 orderNumber={} count={}", orderNumber, event.tickets().size());
        return true;
    }

    private void validateEvent(OrderPaidEvent event) {
        if (event == null || !StringUtils.hasText(event.orderNumber()) || event.tickets() == null
                || event.tickets().isEmpty() || event.quantity() == null
                || event.tickets().size() != event.quantity()) {
            throw new IllegalArgumentException("支付成功事件的订单或购票人信息不完整");
        }
        if (event.userId() == null || event.programId() == null || event.showTimeId() == null
                || event.categoryId() == null || event.unitPrice() == null || event.showTime() == null) {
            throw new IllegalArgumentException("支付成功事件缺少出票必要字段 orderNumber=" + event.orderNumber());
        }
        for (OrderPaidTicket buyer : event.tickets()) {
            if (buyer == null || buyer.ticketUserId() == null) {
                throw new IllegalArgumentException("支付成功事件存在缺少购票人ID的记录 orderNumber=" + event.orderNumber());
            }
        }
    }

    private void confirmQuota(String orderNumber, QuotaHolder holder) {
        if (holder == null) {
            return;
        }
        if (holder.getState() == QuotaHolder.STATE_CONFIRMED) {
            return;
        }
        if (holder.getState() == QuotaHolder.STATE_HELD
                && quotaRepository.transitionState(holder.getId(), QuotaHolder.STATE_HELD, QuotaHolder.STATE_CONFIRMED)) {
            return;
        }
        QuotaHolder latest = quotaRepository.findByOrderNumber(orderNumber).stream().
                filter(candidate -> candidate.getId().equals(holder.getId())).
                findFirst().
                orElse(holder);
        if (latest.getState() == QuotaHolder.STATE_CONFIRMED) {
            return;
        }
        if (latest.getState() == QuotaHolder.STATE_HELD
                && quotaRepository.transitionState(latest.getId(), QuotaHolder.STATE_HELD, QuotaHolder.STATE_CONFIRMED)) {
            return;
        }
        // 占位曾被取消/过期回收：已支付订单必须出票，重新计入额度并强制置为已确认
        quotaRepository.increaseAccountUsage(latest.getShowTimeId(), latest.getUserId(), 1, Integer.MAX_VALUE);
        quotaRepository.increaseIdentityUsage(latest.getShowTimeId(), latest.getIdHash(), 1, Integer.MAX_VALUE);
        quotaRepository.forceConfirmed(latest.getId());
    }

    private String nullToEmpty(String value) {
        return value == null ? "" : value;
    }
}
