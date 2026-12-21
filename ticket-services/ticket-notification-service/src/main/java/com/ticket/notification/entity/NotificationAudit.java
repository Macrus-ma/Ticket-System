package com.ticket.notification.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.ticket.notification.enums.NotificationAuditAction;
import com.ticket.notification.enums.NotificationAuditResult;
import com.ticket.notification.enums.NotificationAuditTargetType;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDateTime;

/**
 * 通知管理操作审计记录。beforeState/afterState 记录业务状态，detail 记录说明或拒绝原因。
 */
@Getter
@Setter
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
@TableName("d_notification_audit")
public class NotificationAudit {

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private Long operatorId;
    private NotificationAuditAction action;
    private NotificationAuditTargetType targetType;
    private String targetId;
    private NotificationAuditResult result;
    private String beforeState;
    private String afterState;
    private String detail;
    @Builder.Default
    private LocalDateTime createTime = LocalDateTime.now();
}
