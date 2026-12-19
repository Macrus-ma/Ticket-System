package com.ticket.order.domain.repository;

import java.util.List;

/**
 * 超时关单延迟队列（Redis ZSet，score 为到期毫秒时间戳）。
 * 用 ZSet 而不是内存延迟队列，是为了服务重启后未处理的订单仍能到期关单。
 */
public interface OrderDelayQueueRepository {

    void schedule(String orderNumber, long delaySeconds);

    /** 取出 score 已到期的订单号，最多 limit 条 */
    List<String> findExpired(long nowEpochMilli, int limit);

    void remove(String orderNumber);
}
