package com.ticket.order.infrastructure.persistence.po;

import com.baomidou.mybatisplus.annotation.TableName;
import com.ticket.common.mybatis.domain.BasePO;
import lombok.Getter;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 订单主表 PO。status 用数字而不是枚举落库，方便和既有 SQL 脚本、对账工具保持一致。
 */
@Getter
@Setter
@TableName("d_order")
public class OrderPO extends BasePO {

    private String orderNumber;
    private String clientToken;
    private Long userId;
    private Long programId;
    private String programTitle;
    private String venueName;
    private Long showTimeId;
    private LocalDateTime showTime;
    private LocalDateTime expireAt;
    private BigDecimal totalAmount;
    private Integer status;
    private LocalDateTime payTime;
    private LocalDateTime cancelTime;
    private BigDecimal refundedAmount;
    private Integer refundedTicketCount;
    private BigDecimal changeSupplementAmount;
    private BigDecimal changeRefundAmount;
    private Integer version;
}
