package com.ticket.order.domain.repository;

import com.ticket.order.domain.model.Order;
import com.ticket.order.domain.model.OrderPage;

import java.time.LocalDateTime;

/**
 * 订单仓储。状态更新方法全部是 CAS 语义（返回是否命中期望状态），
 * 这样并发取消/支付回调不需要分布式锁也不会互相覆盖。
 */
public interface OrderRepository {

    /** 落库订单主表 + 明细 + 购票人快照，必须在同一事务内 */
    void save(Order order);

    Order findByOrderNumber(String orderNumber);

    Order findByClientToken(String clientToken);

    Order findLatestByUserId(Long userId);

    OrderPage pageByUserId(Long userId, Integer status, int page, int size);

    /** CAS 待支付 → 已取消 */
    boolean cancel(String orderNumber, LocalDateTime cancelTime);

    /** CAS 待支付 → 已支付 */
    boolean markPaid(String orderNumber, LocalDateTime payTime);

    /** CAS 已支付 → 已退款 */
    boolean markRefunded(String orderNumber);
}
