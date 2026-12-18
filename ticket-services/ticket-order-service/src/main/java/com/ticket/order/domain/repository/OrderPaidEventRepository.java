package com.ticket.order.domain.repository;

import com.ticket.order.domain.model.OrderPaidOutboxEvent;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 支付成功发件箱仓储。
 */
public interface OrderPaidEventRepository {

    void insert(OrderPaidOutboxEvent event);

    List<OrderPaidOutboxEvent> findDue(LocalDateTime now, int limit);

    int claim(String orderNumber, String token, LocalDateTime now, LocalDateTime until);

    int markPublished(String orderNumber, String token);

    int markRetry(String orderNumber, String token, LocalDateTime nextRetryTime, String error);
}
