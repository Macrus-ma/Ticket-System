package com.ticket.notification.infrastructure.persistence.po;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Getter;
import lombok.Setter;

import java.time.LocalDateTime;

@Getter
@Setter
@TableName("d_notification_preference")
public class NotificationPreferencePO {

    @TableId(type = IdType.INPUT)
    private Long id;

    private Long userId;

    private Integer emailEnabled;

    private Integer smsEnabled;

    private LocalDateTime createTime;

    private LocalDateTime updateTime;
}
