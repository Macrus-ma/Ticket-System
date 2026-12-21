package com.ticket.notification.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.ticket.notification.channel.DeliveryChannel;
import com.ticket.notification.enums.NotificationDeliveryStatus;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDateTime;

/**
 * 站外通知投递任务。eventId + channel 唯一，重复事件不会重复发邮件/短信。
 */
@Getter
@Setter
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
@TableName("d_notification_delivery")
public class NotificationDelivery {

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private Long notificationId;
    private String eventId;
    private Long userId;
    private DeliveryChannel channel;
    private String recipient;
    private String title;
    private String content;
    @Builder.Default
    private NotificationDeliveryStatus status = NotificationDeliveryStatus.PENDING;
    @Builder.Default
    private int attempts = 0;
    @Builder.Default
    private LocalDateTime nextRetryAt = LocalDateTime.now();
    private String claimToken;
    private String lastError;
    private LocalDateTime sentAt;
    @Builder.Default
    private LocalDateTime createTime = LocalDateTime.now();
}
