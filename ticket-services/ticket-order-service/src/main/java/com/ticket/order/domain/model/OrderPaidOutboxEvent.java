package com.ticket.order.domain.model;

import java.time.LocalDateTime;

/**
 * 支付成功事件发件箱记录。状态只区分待投递(0)与已投递(1)：
 * 已投递后由票务消费端幂等出票；消费失败或丢失由票务侧定时补票兜底。
 */
public record OrderPaidOutboxEvent(
        String orderNumber,
        String eventId,
        String payload,
        int retryCount,
        LocalDateTime nextRetryTime
) {
}
