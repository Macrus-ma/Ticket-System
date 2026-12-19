package com.ticket.pay.domain.model;

import com.ticket.api.pay.enums.PayStatus;
import lombok.Getter;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 支付单领域模型。outOrderNo 是支付幂等的业务主键，由订单号确定性生成，
 * 同一订单重复发起支付只会得到同一张支付单。
 */
@Getter
@Setter
public class PayBill {

    private Long id;
    private String outOrderNo;
    private String orderNumber;
    private Long userId;
    private BigDecimal amount;
    private String channel;
    private PayStatus status;
    private String tradeNumber;
    private LocalDateTime payTime;
    private LocalDateTime createTime;
    /** 支付宝查单补偿的下次查询时间；null 表示尚未查询。 */
    private LocalDateTime nextQueryTime;
    /** 已查询次数，用于计算指数退避。 */
    private Integer queryCount;
}
