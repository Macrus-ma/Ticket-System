package com.ticket.notification.domain.channel;

/**
 * 渠道明确判定消息或收件人永久不可投递（例如邮箱地址无效、SMTP 5xx 永久拒绝）。
 * 该异常不进入退避重试，也不计入渠道熔断；dispatcher 直接置为 FAILED。
 */
public class NotificationPermanentChannelException extends RuntimeException {

    public NotificationPermanentChannelException(String message) {
        super(message);
    }

    public NotificationPermanentChannelException(String message, Throwable cause) {
        super(message, cause);
    }
}
