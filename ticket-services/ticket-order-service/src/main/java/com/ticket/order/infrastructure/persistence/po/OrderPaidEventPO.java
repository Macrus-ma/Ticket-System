package com.ticket.order.infrastructure.persistence.po;

import com.baomidou.mybatisplus.annotation.TableName;
import com.ticket.common.mybatis.domain.BasePO;
import lombok.Getter;
import lombok.Setter;

import java.time.LocalDateTime;

/**
 * 支付成功发件箱 PO，按 order_number 与订单主表同分片。
 */
@Getter
@Setter
@TableName("d_order_paid_event")
public class OrderPaidEventPO extends BasePO {

    private String orderNumber;

    private String eventId;

    private String payload;

    private Integer status;

    private Integer retryCount;

    private LocalDateTime nextRetryTime;

    private String lastError;

    private String claimToken;
}
