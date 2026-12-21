package com.ticket.trade.dto.order;

import com.ticket.trade.entity.order.Order;

import java.util.List;

/**
 * 订单分页结果。业务层不依赖 MyBatis-Plus 的 Page，避免分页实现细节渗透到应用层。
 */
public record OrderPage(List<Order> orders, long total, int page, int size) {
}
