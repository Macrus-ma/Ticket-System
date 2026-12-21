package com.ticket.trade.service.impl.order;

import com.ticket.api.order.dto.OrderCreateCommand;
import com.ticket.api.ticket.dto.PurchaseAdmissionCommand;
import com.ticket.api.ticket.dto.PurchaseTicketUser;
import com.ticket.api.user.dto.TicketUserDTO;
import com.ticket.trade.dto.order.OrderAdmissionContext;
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

    private final OrderTicketUserService ticketUserService;
    private final PurchaseAdmissionService purchaseAdmissionService;
    private final long timeoutMinutes;
    private final MeterRegistry meterRegistry;
    private final Timer loadTicketUsersTimer;
    private final Timer ticketAdmitTimer;

    public OrderAdmissionService(OrderTicketUserService ticketUserService, PurchaseAdmissionService purchaseAdmissionService,
                                 MeterRegistry meterRegistry,
                                 @Value("${ticket.order.timeout-minutes:10}") long timeoutMinutes) {
        this.ticketUserService = ticketUserService;
        this.purchaseAdmissionService = purchaseAdmissionService;
        this.meterRegistry = meterRegistry;
        this.timeoutMinutes = timeoutMinutes;
        this.loadTicketUsersTimer = Timer.builder("ticket.order.create.loadTicketUsers").register(meterRegistry);
        this.ticketAdmitTimer = Timer.builder("ticket.order.create.ticketAdmit").register(meterRegistry);
    }

    public void admit(String orderNumber, OrderCreateCommand command, OrderAdmissionContext context) {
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
        time(ticketAdmitTimer, () -> {
            purchaseAdmissionService.admit(admission);
            return null;
        });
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
