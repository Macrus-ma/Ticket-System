package com.ticket.program.domain.repository;

import com.ticket.program.domain.model.StockLog;

import java.util.List;
import java.time.LocalDateTime;
import java.util.Optional;

/**
 * 库存流水仓储。唯一索引 (order_number, type) 是幂等兜底，重复写入会抛 DuplicateKeyException。
 */
public interface StockLogRepository {

    Optional<StockLog> findByOrderNumberAndType(String orderNumber, int type);

    /**
     * 按订单号查询全部流水（扣减 + 释放）。
     * 对账需要同时看到两类流水，逐类查询会多一次远程调用。
     */
    List<StockLog> findByOrderNumber(String orderNumber);

    List<StockLog> findUnreleased(LocalDateTime through, LocalDateTime afterTime, long afterId);

    void insert(StockLog stockLog);
}
