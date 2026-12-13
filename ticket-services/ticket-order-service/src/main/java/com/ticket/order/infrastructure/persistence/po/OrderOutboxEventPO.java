package com.ticket.order.infrastructure.persistence.po;

import com.baomidou.mybatisplus.annotation.TableName;
import com.ticket.common.mybatis.domain.BasePO;
import lombok.Getter;
import lombok.Setter;

import java.time.LocalDateTime;

/**
 * 下单事件发件箱 PO。
 * <p>与订单主表一样按 order_number 分片，保证「事件行」和「订单行」落在同一个物理分片，
 * 消费确认与订单落库可以在同一个本地事务语义下推进。</p>
 */
@Getter
@Setter
@TableName("d_order_event")
public class OrderOutboxEventPO extends BasePO {

    private String orderNumber;

    private String eventId;

    private String payload;

    private Integer status;

    private Integer retryCount;

    private LocalDateTime nextRetryTime;

    private String lastError;

    private String claimToken;
}
