package com.ticket.notification.domain.channel;

/**
 * 站外通知渠道。站内信直接落站内信表，不经过渠道 SPI；这里只描述邮件、短信等外部副作用。
 */
public enum DeliveryChannel {
    EMAIL,
    SMS
}
