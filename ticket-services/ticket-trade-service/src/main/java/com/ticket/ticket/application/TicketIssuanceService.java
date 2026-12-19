package com.ticket.ticket.application;

import com.ticket.api.ticket.event.OrderPaidEvent;
import com.ticket.api.ticket.event.OrderPaidTicket;
import com.ticket.common.core.util.SnowflakeIdGenerator;
import com.ticket.ticket.domain.model.QuotaHolder;
import com.ticket.ticket.domain.model.Ticket;
import com.ticket.ticket.domain.repository.QuotaRepository;
import com.ticket.ticket.domain.repository.TicketRepository;
import com.ticket.ticket.domain.service.IdNumberHasher;
import com.ticket.ticket.domain.service.TicketCodeGenerator;
import com.ticket.trade.notification.application.NotificationOutboxService;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.util.List;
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

    private final TicketRepository tickets;
    private final QuotaRepository quotaRepository;
    private final NotificationOutboxService notificationOutbox;

    @Transactional(rollbackFor = Exception.class)
    public void issue(OrderPaidEvent event) {
        validateEvent(event);
        String orderNumber = event.orderNumber();
        if (tickets.existsByOrderNumber(orderNumber)) {
            return;
        }
        Map<Long, QuotaHolder> holders = quotaRepository.findByOrderNumber(orderNumber).stream().
                collect(Collectors.toMap(QuotaHolder::ticketUserId, Function.identity(), (left, right) -> left));
        LocalDateTime now = LocalDateTime.now();
        for (OrderPaidTicket buyer : event.tickets()) {
            QuotaHolder holder = holders.get(buyer.ticketUserId());
            confirmQuota(orderNumber, holder);
            String holderName = holder != null ? holder.holderName() : nullToEmpty(buyer.name());
            Integer idType = holder != null ? holder.idType() : 1;
            String idLast4 = holder != null ? holder.idLast4()
                    : IdNumberHasher.last4(buyer.maskedIdNumber() == null ? "" : buyer.maskedIdNumber());
            String idHash = holder != null ? holder.idHash() : null;
            Ticket ticket = new Ticket(
                    SnowflakeIdGenerator.getInstance().nextId(),
                    TicketCodeGenerator.generate(),
                    orderNumber,
                    buyer.ticketUserId(),
                    event.userId(),
                    event.programId(),
                    event.showTimeId(),
                    event.categoryId(),
                    event.categoryName(),
                    event.programTitle(),
                    event.venueName(),
                    event.showTime(),
                    buyer.seatNo(),
                    nullToEmpty(buyer.seatInfo()),
                    event.unitPrice(),
                    holderName,
                    idType,
                    idLast4,
                    idHash,
                    Ticket.STATUS_VALID,
                    0,
                    now,
                    null,
                    null);
            tickets.insert(ticket);
        }
        notificationOutbox.appendTicketIssued(event);
        log.info("支付成功出票完成 orderNumber={} count={}", orderNumber, event.tickets().size());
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
        if (holder.state() == QuotaHolder.STATE_CONFIRMED) {
            return;
        }
        if (holder.state() == QuotaHolder.STATE_HELD
                && quotaRepository.transitionState(holder.id(), QuotaHolder.STATE_HELD, QuotaHolder.STATE_CONFIRMED)) {
            return;
        }
        QuotaHolder latest = quotaRepository.findByOrderNumber(orderNumber).stream().
                filter(candidate -> candidate.id().equals(holder.id())).
                findFirst().
                orElse(holder);
        if (latest.state() == QuotaHolder.STATE_CONFIRMED) {
            return;
        }
        if (latest.state() == QuotaHolder.STATE_HELD
                && quotaRepository.transitionState(latest.id(), QuotaHolder.STATE_HELD, QuotaHolder.STATE_CONFIRMED)) {
            return;
        }
        // 占位曾被取消/过期回收：已支付订单必须出票，重新计入额度并强制置为已确认
        quotaRepository.increaseAccountUsage(latest.showTimeId(), latest.userId(), 1, Integer.MAX_VALUE);
        quotaRepository.increaseIdentityUsage(latest.showTimeId(), latest.idHash(), 1, Integer.MAX_VALUE);
        quotaRepository.forceConfirmed(latest.id());
    }

    private String nullToEmpty(String value) {
        return value == null ? "" : value;
    }
}
