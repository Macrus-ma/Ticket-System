package com.ticket.trade.entity.order;

import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableName;
import com.ticket.api.order.enums.OrderStatus;
import com.ticket.common.mybatis.domain.BasePO;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/** 订单主表及查询时装配的明细。 */
@Getter
@Setter
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
@TableName("d_order")
public class Order extends BasePO {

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
    private OrderStatus status;
    private LocalDateTime payTime;
    /** 非空表示已持久化的出票任务，认领时更新为租约到期时间。 */
    private LocalDateTime issueNextAttemptAt;
    private LocalDateTime cancelTime;
    @Builder.Default
    private BigDecimal refundedAmount = BigDecimal.ZERO;
    @Builder.Default
    private Integer refundedTicketCount = 0;
    @Builder.Default
    private BigDecimal changeSupplementAmount = BigDecimal.ZERO;
    @Builder.Default
    private BigDecimal changeRefundAmount = BigDecimal.ZERO;
    @Builder.Default
    @TableField(exist = false)
    private List<OrderItem> items = new ArrayList<>();
    @Builder.Default
    @TableField(exist = false)
    private List<OrderTicketUser> tickets = new ArrayList<>();

    /** 异步落单标记：事件已投递、消费方尚未落库时为 true（不持久化，仅用于响应） */
    @TableField(exist = false)
    private boolean pending;
    @TableField(exist = false)
    private Integer failureCode;
    @TableField(exist = false)
    private String failureReason;
    /** 与订单表 version 列对应，仅由既有状态 SQL 维护，不使用 MyBatis-Plus 乐观锁插件。 */
    @Builder.Default
    private Integer version = 0;
}
