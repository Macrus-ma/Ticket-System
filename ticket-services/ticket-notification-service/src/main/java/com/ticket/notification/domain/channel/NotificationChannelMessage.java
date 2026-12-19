package com.ticket.notification.domain.channel;

/**
 * 渠道发送命令：包含投递任务需要的全部快照，发送时不再查询站内信或交易数据。
 */
public record NotificationChannelMessage(
        Long deliveryId,
        String eventId,
        Long userId,
        DeliveryChannel channel,
        String recipient,
        String title,
        String content
) {
}
