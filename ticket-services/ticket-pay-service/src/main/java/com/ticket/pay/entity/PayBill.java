package com.ticket.pay.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import com.ticket.api.pay.enums.PayStatus;
import com.ticket.common.mybatis.domain.BasePO;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 支付单领域模型。outOrderNo 是支付幂等的业务主键，由订单号确定性生成，
 * 同一订单重复发起支付只会得到同一张支付单。
 */
@Getter
@Setter
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
@TableName("d_pay_bill")
public class PayBill extends BasePO {

    public static final String BIZ_ORDER = "ORDER";
    public static final String BIZ_CHANGE_DIFF = "CHANGE_DIFF";

    private String outOrderNo;
    private String orderNumber;
    /** 业务类型：ORDER 订单支付、CHANGE_DIFF 改签差价；历史数据默认 ORDER。 */
    private String bizType;
    /** 业务单号：订单支付为订单号，改签差价为改签单号。 */
    private String bizNo;
    private Long userId;
    private BigDecimal amount;
    private String channel;
    @Builder.Default
    private PayStatus status = PayStatus.NO_PAY;
    private String tradeNumber;
    private LocalDateTime payTime;
    @Builder.Default
    private Integer version = 0;
    /** 支付宝查单补偿的下次查询时间；null 表示尚未查询。 */
    private LocalDateTime nextQueryTime;
    /** 已查询次数，用于计算指数退避。 */
    private Integer queryCount;

    /** 是否原订单支付单；改签差价支付单只确认支付，不触发原订单 PAID 通知。 */
    public boolean isOrderBill() {
        return bizType == null || bizType.isBlank() || BIZ_ORDER.equals(bizType);
    }
}
