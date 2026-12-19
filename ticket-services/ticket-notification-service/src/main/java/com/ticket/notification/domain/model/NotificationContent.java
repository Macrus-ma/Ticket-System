package com.ticket.notification.domain.model;

/**
 * 通知文案的渲染结果；与消息渠道无关，同一事件可被多个通道复用。
 */
public record NotificationContent(
        String title,
        String content,
        String bizNo
) {
}
