package com.ticket.order.domain.model;

import java.time.LocalDateTime;

/**
 * 下单事件发件箱记录（领域模型）。
 * <p>
 * 发件箱解决的是「扣库存成功」与「订单落库」之间的空窗：
 * 事件先持久化再投递，进程崩溃、broker 抖动、消费者长时间不可用时都能靠库里的记录重投或判死补偿，
 * 而不是只依赖一条在途消息。
 * </p>
 */
public record OrderOutboxEvent(
        String orderNumber,
        String eventId,
        String payload,
        OutboxStatus status,
        int retryCount,
        LocalDateTime nextRetryTime,
        LocalDateTime createTime,
        String lastError
) {

    /** 新建待投递事件：nextRetryTime 设为当前时间，投递前后任意时刻崩溃都能被重投任务捞到 */
    public static OrderOutboxEvent pending(String orderNumber, String eventId, String payload, LocalDateTime now) {
        return new OrderOutboxEvent(orderNumber, eventId, payload, OutboxStatus.PENDING, 0, now, now, null);
    }

    /** 本地落单事件：订单已提交，发件箱只负责异步投递通知。 */
    public static OrderOutboxEvent pendingLocal(String orderNumber, String eventId, String payload, LocalDateTime now) {
        return new OrderOutboxEvent(orderNumber, eventId, payload, OutboxStatus.LOCAL_PENDING, 0, now, now, null);
    }

    public boolean isDead() {
        return status == OutboxStatus.DEAD;
    }

    public boolean isTerminal() {
        return status == OutboxStatus.CONSUMED || status == OutboxStatus.DEAD;
    }
}
