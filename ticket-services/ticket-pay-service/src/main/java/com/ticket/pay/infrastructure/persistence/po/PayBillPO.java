package com.ticket.pay.infrastructure.persistence.po;

import com.baomidou.mybatisplus.annotation.TableName;
import com.ticket.common.mybatis.domain.BasePO;
import lombok.Getter;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 支付单 PO。
 */
@Getter
@Setter
@TableName("d_pay_bill")
public class PayBillPO extends BasePO {

    private String outOrderNo;
    private String orderNumber;
    private String bizType;
    private String bizNo;
    private Long userId;
    private BigDecimal amount;
    private String channel;
    private Integer status;
    private String tradeNumber;
    private LocalDateTime payTime;
    private Integer version;
    /** 支付宝查单补偿的下次查询时间；由查询补偿任务维护。 */
    private LocalDateTime nextQueryTime;
    /** 已查询次数，用于计算指数退避。 */
    private Integer queryCount;
}
