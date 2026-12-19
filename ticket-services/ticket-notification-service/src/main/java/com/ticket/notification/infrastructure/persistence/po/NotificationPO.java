package com.ticket.notification.infrastructure.persistence.po;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Getter;
import lombok.Setter;

import java.time.LocalDateTime;

@Getter
@Setter
@TableName("d_notification")
public class NotificationPO {

    @TableId(type = IdType.INPUT)
    private Long id;

    private String eventId;

    private Long userId;

    private String type;

    private String title;

    private String content;

    private String orderNumber;

    private String bizNo;

    private LocalDateTime occurredAt;

    private LocalDateTime readAt;

    private LocalDateTime createTime;
}
