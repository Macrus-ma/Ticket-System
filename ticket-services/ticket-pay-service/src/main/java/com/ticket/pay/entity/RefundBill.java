package com.ticket.pay.entity;

import com.baomidou.mybatisplus.annotation.FieldStrategy;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableName;
import com.ticket.common.mybatis.domain.BasePO;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 退款单领域模型。out_order_no 唯一；refundScene 区分旧的整单退款（1，触发订单回写与整单库存释放）
 * 和票务服务编排的票级退款（2，金额可部分、只回写支付退款单本身，订单台账由票务服务维护）。
 */
@Getter
@Setter
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
@TableName("d_refund_bill")
public class RefundBill extends BasePO {

    public static final int STATUS_PROCESSING = 1;
    public static final int STATUS_SUCCESS = 2;
    public static final int STATUS_FAILED = 3;
    public static final int SCENE_LEGACY = 1;
    public static final int SCENE_TICKET = 2;
    public static final String BIZ_TICKET_REFUND = "TICKET_REFUND";
    public static final String BIZ_CHANGE_REFUND = "CHANGE_REFUND";
    public static final String BIZ_LATE_PAYMENT = "LATE_PAYMENT";
    public static final String BIZ_ORDER_REFUND = "ORDER_REFUND";

    private String outOrderNo;
    private Long payBillId;
    private String orderNumber;
    private String bizType;
    private String bizNo;
    /** 聚合成父请求后，子退款单通过它指向父请求号；普通退款为空。 */
    private String parentRefundRequestNo;
    /** 1 聚合父请求汇总行，不参与渠道处理/重试/可退金额计算。 */
    @Builder.Default
    private Integer aggregateFlag = 0;
    /** 实际处理退款的支付单渠道（聚合父请求为空）。 */
    private String channel;
    @Builder.Default
    private Integer refundScene = SCENE_LEGACY;
    private BigDecimal amount;
    private Integer status;
    @Builder.Default
    private String reason = "";
    private String failReason;
    @TableField(insertStrategy = FieldStrategy.NEVER)
    private LocalDateTime refundTime;
    @Builder.Default
    private LocalDateTime nextAttemptAt = LocalDateTime.now();
    @Builder.Default
    @TableField(insertStrategy = FieldStrategy.NEVER)
    private boolean orderSynchronized = false;
    /** 非持久化汇总值：父请求下已成功子单金额，用于调用方判断部分退款已发生。 */
    @TableField(exist = false)
    private BigDecimal successAmount;

    public boolean isAggregate() {
        return Integer.valueOf(1).equals(aggregateFlag);
    }
}
