package com.ticket.order.domain.model;

import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.Setter;

import java.math.BigDecimal;

/**
 * 订单票档明细快照。价格在下单时固化，后续票档调价不影响历史订单。
 */
@Getter
@Setter
@AllArgsConstructor
public class OrderItem {

    private Long categoryId;
    private String categoryName;
    private BigDecimal price;
    private Integer quantity;
}
