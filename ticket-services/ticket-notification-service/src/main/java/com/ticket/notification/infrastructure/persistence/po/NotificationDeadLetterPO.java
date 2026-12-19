package com.ticket.notification.infrastructure.persistence.po;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Getter;
import lombok.Setter;

import java.time.LocalDateTime;

@Getter
@Setter
@TableName("d_notification_dead_letter")
public class NotificationDeadLetterPO {

    @TableId(type = IdType.INPUT)
    private Long id;

    private String eventId;

    private String eventType;

    private String orderNumber;

    private Long userId;

    private String messageJson;

    private String errorMessage;

    private Integer attempts;

    private Integer status;

    private Integer replayCount;

    private LocalDateTime lastReplayedAt;

    private LocalDateTime createTime;
}
