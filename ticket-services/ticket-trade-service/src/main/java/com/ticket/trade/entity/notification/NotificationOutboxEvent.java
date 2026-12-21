package com.ticket.trade.entity.notification;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.ticket.trade.enums.notification.NotificationOutboxStatus;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDateTime;

/**
 * 通知发件箱事件。messageJson 是已经序列化好的完整消息体，relay 不再拼装业务字段。
 */
@Getter
@Setter
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
@TableName("d_trade_notification_outbox")
public class NotificationOutboxEvent {

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private String eventId;
    private String eventType;
    private Long userId;
    private String orderNumber;
    private String messageJson;
    @Builder.Default
    private NotificationOutboxStatus status = NotificationOutboxStatus.PENDING;
    @Builder.Default
    private int attempts = 0;
    @Builder.Default
    private LocalDateTime nextRetryAt = LocalDateTime.now();
    private String claimToken;
    private String lastError;
    @Builder.Default
    private LocalDateTime createTime = LocalDateTime.now();
    private LocalDateTime sentAt;
}
