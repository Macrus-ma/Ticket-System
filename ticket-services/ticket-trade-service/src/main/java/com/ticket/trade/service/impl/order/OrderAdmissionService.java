package com.ticket.trade.service.impl.order;

import com.ticket.api.order.dto.OrderCreateCommand;
import com.ticket.api.ticket.dto.PurchaseAdmissionCommand;
import com.ticket.api.ticket.dto.PurchaseTicketUser;
import com.ticket.api.user.dto.TicketUserDTO;
import com.ticket.common.core.api.ResultCode;
import com.ticket.common.core.exception.BusinessException;
import com.ticket.trade.dto.order.OrderAdmissionContext;
import com.ticket.trade.entity.ticket.QuotaHolder;
import com.ticket.trade.repository.ticket.QuotaRepository;
import com.ticket.trade.rule.ticket.IdNumberHasher;
import com.ticket.trade.service.ticket.PurchaseAdmissionService;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 调本进程内的票务准入模块（风控 + 验证码 + 实名限购额度预占）与额度释放；与订单合并后不再是远程调用。
 * 准入失败会直接抛出业务异常，调用方不得继续扣库存或落单。
 */
@Service
public class OrderAdmissionService {

    private static final Logger log = LoggerFactory.getLogger(OrderAdmissionService.class);

    private final SeatHold seatHold;
    private final OrderTicketUserService ticketUserService;
    private final PurchaseAdmissionService purchaseAdmissionService;
    private final QuotaRepository quotaRepository;
    private final IdNumberHasher idNumberHasher;
    private final long timeoutMinutes;
    private final MeterRegistry meterRegistry;
    private final Timer loadTicketUsersTimer;
    private final Timer ticketAdmitTimer;

    public OrderAdmissionService(OrderTicketUserService ticketUserService, PurchaseAdmissionService purchaseAdmissionService,
                                 QuotaRepository quotaRepository, IdNumberHasher idNumberHasher,
                                 MeterRegistry meterRegistry, SeatHold seatHold,
                                 @Value("${ticket.order.timeout-minutes:10}") long timeoutMinutes) {
        this.seatHold = seatHold;
        this.quotaRepository = quotaRepository;
        this.idNumberHasher = idNumberHasher;
        this.ticketUserService = ticketUserService;
        this.purchaseAdmissionService = purchaseAdmissionService;
        this.meterRegistry = meterRegistry;
        this.timeoutMinutes = timeoutMinutes;
        this.loadTicketUsersTimer = Timer.builder("ticket.order.create.loadTicketUsers").register(meterRegistry);
        this.ticketAdmitTimer = Timer.builder("ticket.order.create.ticketAdmit").register(meterRegistry);
    }

    public List<TicketUserDTO> admit(String orderNumber, OrderCreateCommand command, OrderAdmissionContext context) {
        OrderAdmissionContext effective = context == null ? OrderAdmissionContext.empty() : context;
        List<TicketUserDTO> ticketUsers = time(loadTicketUsersTimer,
                () -> ticketUserService.loadTicketUsers(command.userId(), command.ticketUserIds()));
        List<PurchaseTicketUser> buyers = ticketUsers.stream().
                map(user -> new PurchaseTicketUser(user.id(), user.name(), user.idType(), user.idNumber())).
                toList();
        PurchaseAdmissionCommand admission = new PurchaseAdmissionCommand(
                orderNumber,
                command.userId(),
                command.programId(),
                command.showTimeId(),
                command.categoryId(),
                command.quantity(),
                buyers,
                effective.clientIp(),
                effective.deviceId(),
                effective.captchaId(),
                effective.captchaCode(),
                LocalDateTime.now().plusMinutes(timeoutMinutes));
        seatHold.claim(orderNumber, command);
        try {
            time(ticketAdmitTimer, () -> {
                purchaseAdmissionService.admit(admission);
                return null;
            });
        } catch (RuntimeException failure) {
            seatHold.release(orderNumber, command);
            throw failure;
        }
        return ticketUsers;
    }

    public boolean hasReservation(String number) {
        return !quotaRepository.findByOrderNumber(number).isEmpty();
    }

    /** 跨库恢复时必须确认同一次准入的实名占位仍完整，不能只根据请求行扣库存。 */
    public List<TicketUserDTO> reloadAdmittedBuyers(String number, OrderCreateCommand command) {
        List<QuotaHolder> holders = quotaRepository.findByOrderNumber(number);
        List<TicketUserDTO> users = time(loadTicketUsersTimer,
                () -> ticketUserService.loadTicketUsers(command.userId(), command.ticketUserIds()));
        if (holders.size() != users.size()) {
            throw new BusinessException(ResultCode.CONFLICT, "下单额度占位不完整");
        }
        LocalDateTime now = LocalDateTime.now();
        for (TicketUserDTO user : users) {
            boolean held = holders.stream().anyMatch(holder ->
                    user.id().equals(holder.getTicketUserId())
                            && command.userId().equals(holder.getUserId())
                            && command.programId().equals(holder.getProgramId())
                            && (command.showTimeId() == null || command.showTimeId().equals(holder.getShowTimeId()))
                            && holder.getState() == QuotaHolder.STATE_HELD
                            && holder.getExpireAt() != null && holder.getExpireAt().isAfter(now)
                            && holder.getHolderName().equals(user.name().trim())
                            && holder.getIdType().equals(user.idType() == null ? 1 : user.idType())
                            && holder.getIdHash().equals(idNumberHasher.hash(user.idNumber())));
            if (!held) {
                throw new BusinessException(ResultCode.CONFLICT, "实名信息或额度占位已变化，请重新下单");
            }
        }
        return users;
    }

    /**
     * 释放未支付订单的额度预占。失败只记录告警：票务侧有过期回收兜底，
     * 不能因为额度释放失败阻断库存释放或取消订单。
     */
    public void release(String orderNumber) {
        try {
            purchaseAdmissionService.release(orderNumber);
        } catch (RuntimeException e) {
            log.warn("释放实名限购额度失败，票务侧将按过期时间兜底回收 orderNumber={}", orderNumber, e);
        }
    }

    private <T> T time(Timer timer, java.util.function.Supplier<T> action) {
        Timer.Sample sample = Timer.start(meterRegistry);
        try {
            return action.get();
        } finally {
            sample.stop(timer);
        }
    }
}
