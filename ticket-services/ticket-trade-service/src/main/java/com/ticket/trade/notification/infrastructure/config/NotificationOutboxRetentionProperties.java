package com.ticket.trade.notification.infrastructure.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 通知 Outbox 已中继事件保留期，默认 30 天。
 */
@Getter
@Setter
@ConfigurationProperties(prefix = "ticket.notification.outbox.retention")
public class NotificationOutboxRetentionProperties {

    private int sentDays = 30;
}
