package com.ticket.notification.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDateTime;

/**
 * 用户的站外通知偏好。站内信始终接收，偏好只控制邮件与短信；
 * 没有记录时视为两项都开启。
 */
@Getter
@Setter
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
@TableName("d_notification_preference")
public class NotificationPreference {

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private Long userId;
    @Builder.Default
    private boolean emailEnabled = true;
    @Builder.Default
    private boolean smsEnabled = true;
    private LocalDateTime createTime;
    private LocalDateTime updateTime;
}
