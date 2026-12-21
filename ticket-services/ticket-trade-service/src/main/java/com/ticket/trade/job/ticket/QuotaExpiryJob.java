package com.ticket.trade.job.ticket;

import com.ticket.api.order.enums.OrderStatus;
import com.ticket.trade.mapper.ticket.QuotaHolderMapper;
import com.ticket.trade.repository.order.OrderRepository;
import com.ticket.trade.repository.ticket.QuotaRepository;
import com.ticket.trade.service.impl.ticket.QuotaReservationService;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 回收未支付订单残留的额度预占。订单取消/超时会主动释放，这里兜底进程崩溃或调用丢失的情况。
 * 多实例并发跑也安全：状态条件更新只有一个实例能成功，计数只在该成功更新后扣减。
 */
@Component
@RequiredArgsConstructor
public class QuotaExpiryJob {

    private static final Logger log = LoggerFactory.getLogger(QuotaExpiryJob.class);
    private static final int BATCH_SIZE = 100;

    private final QuotaRepository quotaRepository;
    private final OrderRepository orderRepository;
    private final QuotaHolderMapper quotaHolderMapper;
    private final QuotaReservationService quotaReservationService;

    @Scheduled(fixedDelayString = "${ticket.ticket.quota.cleanup-interval-ms:30000}")
    public void cleanupExpiredHolds() {
        try {
            List<String> due = quotaRepository.findExpiredHeldOrderNumbers(LocalDateTime.now(), BATCH_SIZE);
            for (String orderNumber : due) {
                try {
                    // 支付回调和出票之间仍需占用实名额度，待支付订单也必须先由关单 CAS 决定结果。
                    OrderStatus status = orderRepository.findStatusByOrderNumber(orderNumber).
                            map(order -> order.getStatus()).orElse(null);
                    if (status == OrderStatus.NO_PAY || status == OrderStatus.PAID) {
                        LocalDateTime now = LocalDateTime.now();
                        quotaHolderMapper.deferExpiry(orderNumber, now, now.plusMinutes(1));
                    } else {
                        quotaReservationService.releaseHeld(orderNumber);
                    }
                } catch (RuntimeException e) {
                    log.warn("回收过期额度占用失败，等待下一轮重试 orderNumber={}", orderNumber, e);
                }
            }
        } catch (RuntimeException e) {
            log.error("扫描过期额度占用失败，等待下一轮重试", e);
        }
    }
}
