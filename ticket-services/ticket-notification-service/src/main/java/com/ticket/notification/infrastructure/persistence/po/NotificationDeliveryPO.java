package com.ticket.notification.infrastructure.persistence.po;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Getter;
import lombok.Setter;

import java.time.LocalDateTime;

@Getter
@Setter
@TableName("d_notification_delivery")
public class NotificationDeliveryPO {

    @TableId(type = IdType.INPUT)
    private Long id;

    private Long notificationId;

    private String eventId;

    private Long userId;

    private String channel;

    private String recipient;

    private String title;

    private String content;

    private Integer status;

    private Integer attempts;

    private LocalDateTime nextRetryAt;

    private String claimToken;

    private String lastError;

    private LocalDateTime sentAt;

    private LocalDateTime createTime;
}
