package com.ticket.order.domain.model;

import java.util.List;

/**
 * 订单分页结果。领域层不依赖 MyBatis-Plus 的 Page，避免分页实现细节渗透到应用层。
 */
public record OrderPage(List<Order> orders, long total, int page, int size) {
}
