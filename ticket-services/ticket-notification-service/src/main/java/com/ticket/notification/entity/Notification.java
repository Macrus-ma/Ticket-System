package com.ticket.notification.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.ticket.api.notification.event.NotificationEventType;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDateTime;

/**
 * 用户站内通知。eventId 全局唯一，是消息重复投递时的幂等键；readAt 为空表示未读。
 */
@Getter
@Setter
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
@TableName("d_notification")
public class Notification {

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private String eventId;
    private Long userId;
    private NotificationEventType type;
    private String title;
    private String content;
    private String orderNumber;
    private String bizNo;
    private LocalDateTime occurredAt;
    private LocalDateTime readAt;
    @Builder.Default
    private LocalDateTime createTime = LocalDateTime.now();

    public boolean isRead() {
        return readAt != null;
    }
}
