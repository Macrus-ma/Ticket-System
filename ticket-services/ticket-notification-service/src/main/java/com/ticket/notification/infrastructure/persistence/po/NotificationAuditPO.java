package com.ticket.notification.infrastructure.persistence.po;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Getter;
import lombok.Setter;

import java.time.LocalDateTime;

@Getter
@Setter
@TableName("d_notification_audit")
public class NotificationAuditPO {

    @TableId(type = IdType.INPUT)
    private Long id;

    private Long operatorId;

    private String action;

    private String targetType;

    private String targetId;

    private String result;

    private String beforeState;

    private String afterState;

    private String detail;

    private LocalDateTime createTime;
}
