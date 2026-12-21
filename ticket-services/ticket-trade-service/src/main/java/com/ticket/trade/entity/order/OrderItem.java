package com.ticket.trade.entity.order;

import com.baomidou.mybatisplus.annotation.TableName;
import com.ticket.common.mybatis.domain.BasePO;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.math.BigDecimal;

/**
 * 订单票档明细快照。价格在下单时固化，后续票档调价不影响历史订单。
 */
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
@TableName("d_order_item")
public class OrderItem extends BasePO {

    private Long orderId;
    private String orderNumber;
    private Long categoryId;
    private String categoryName;
    private BigDecimal price;
    private Integer quantity;

    public OrderItem(Long categoryId, String categoryName, BigDecimal price, Integer quantity) {
        this.categoryId = categoryId;
        this.categoryName = categoryName;
        this.price = price;
        this.quantity = quantity;
    }
}
