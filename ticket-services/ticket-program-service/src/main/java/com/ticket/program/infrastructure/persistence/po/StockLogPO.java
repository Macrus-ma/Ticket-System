package com.ticket.program.infrastructure.persistence.po;

import com.baomidou.mybatisplus.annotation.TableName;
import com.ticket.common.mybatis.domain.BasePO;
import lombok.Getter;
import lombok.Setter;

/**
 * 库存流水 PO。唯一索引 uk_order_type(order_number, type) 保证同一订单同类操作只落一条。
 */
@Getter
@Setter
@TableName("d_stock_log")
public class StockLogPO extends BasePO {

    private String orderNumber;
    private String operationId;
    private Long programId;
    private Long categoryId;
    private Long showTimeId;
    private java.time.LocalDateTime showTime;
    private String categoryName;
    private java.math.BigDecimal unitPrice;
    private Integer quantity;
    private Integer type;
    private Integer remainAfter;
    private String seatMode;
    private String seatInfo;
}
