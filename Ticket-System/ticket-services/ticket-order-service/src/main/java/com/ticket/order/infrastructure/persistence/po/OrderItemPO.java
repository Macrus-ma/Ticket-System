package com.ticket.order.infrastructure.persistence.po;

import com.baomidou.mybatisplus.annotation.TableName;
import com.ticket.common.mybatis.domain.BasePO;
import lombok.Getter;
import lombok.Setter;

import java.math.BigDecimal;

/**
 * 订单票档明细 PO。
 */
@Getter
@Setter
@TableName("d_order_item")
public class OrderItemPO extends BasePO {

    private Long orderId;
    private String orderNumber;
    private Long categoryId;
    private String categoryName;
    private BigDecimal price;
    private Integer quantity;
}
