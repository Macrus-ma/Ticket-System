package com.ticket.notification.infrastructure.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 通知服务数据保留期配置，默认保留已读站内信 90 天、已结束投递 30 天、
 * 已重放死信 30 天、管理审计 180 天。
 */
@Getter
@Setter
@ConfigurationProperties(prefix = "ticket.notification.retention")
public class NotificationRetentionProperties {

    private int readNotificationDays = 90;

    private int deliveryDays = 30;

    private int replayedDeadLetterDays = 30;

    private int auditDays = 180;
}
