package com.ticket.program.domain.repository;

import com.ticket.program.domain.model.StockLog;

import java.util.Optional;

/**
 * 库存流水仓储。唯一索引 (order_number, type) 是幂等兜底，重复写入会抛 DuplicateKeyException。
 */
public interface StockLogRepository {

    Optional<StockLog> findByOrderNumberAndType(String orderNumber, int type);

    void insert(StockLog stockLog);
}
