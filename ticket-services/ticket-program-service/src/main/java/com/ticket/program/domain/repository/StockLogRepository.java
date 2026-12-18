package com.ticket.program.domain.repository;

import com.ticket.program.domain.model.StockLog;

import java.util.Collection;
import java.util.List;
import java.time.LocalDateTime;
import java.util.Optional;

/**
 * 库存流水仓储。唯一索引 (order_number, type) 是幂等兜底，重复写入会抛 DuplicateKeyException。
 */
public interface StockLogRepository {

    /** 按库存操作幂等号查询；旧整单接口使用 订单号:1/2，按票与改签操作使用售后单生成的唯一号 */
    Optional<StockLog> findByOperationId(String operationId);

    /** 一次查出多个幂等操作号，减少扣减/释放事务里的查询次数。 */
    List<StockLog> findByOperationIds(Collection<String> operationIds);

    /**
     * 按订单号查询全部流水（扣减 + 释放）。
     * 对账需要同时看到两类流水，逐类查询会多一次远程调用。
     */
    List<StockLog> findByOrderNumber(String orderNumber);

    List<StockLog> findUnreleased(LocalDateTime through, LocalDateTime afterTime, long afterId);

    void insert(StockLog stockLog);

    /** 批量写入同类库存流水，减少批量扣减事务内逐单 INSERT 的往返与锁持有时间。 */
    void insertAll(List<StockLog> stockLogs);
}
