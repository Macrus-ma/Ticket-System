package com.ticket.order.domain.repository;

/**
 * 下单幂等键仓储（Redis SETNX）。
 * Redis 只是第一道闸门，真正的唯一性由 d_order.client_token 唯一索引兜底。
 */
public interface OrderIdempotencyRepository {

    boolean tryAcquire(String clientToken);

    void release(String clientToken);
}
