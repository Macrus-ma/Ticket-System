package com.ticket.notification.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.ticket.notification.enums.NotificationDeadLetterStatus;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDateTime;

/**
 * 消费死信：保存原始消息体和最后一次消费错误，管理端可据此排查并重新投递。
 */
@Getter
@Setter
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
@TableName("d_notification_dead_letter")
public class NotificationDeadLetter {

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private String eventId;
    private String eventType;
    private String orderNumber;
    private Long userId;
    private String messageJson;
    private String errorMessage;
    @Builder.Default
    private int attempts = 0;
    @Builder.Default
    private NotificationDeadLetterStatus status = NotificationDeadLetterStatus.PENDING;
    @Builder.Default
    private int replayCount = 0;
    private LocalDateTime lastReplayedAt;
    @Builder.Default
    private LocalDateTime createTime = LocalDateTime.now();
}
