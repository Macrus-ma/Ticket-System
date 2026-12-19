package com.ticket.trade.notification.infrastructure.persistence.po;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Getter;
import lombok.Setter;

import java.time.LocalDateTime;

@Getter
@Setter
@TableName("d_trade_notification_outbox")
public class NotificationOutboxPO {

    @TableId(type = IdType.INPUT)
    private Long id;

    private String eventId;

    private String eventType;

    private Long userId;

    private String orderNumber;

    private String messageJson;

    private Integer status;

    private Integer attempts;

    private LocalDateTime nextRetryAt;

    private String claimToken;

    private String lastError;

    private LocalDateTime createTime;

    private LocalDateTime sentAt;
}
