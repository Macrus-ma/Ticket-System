package com.ticket.program.domain.repository;

import com.ticket.program.domain.model.TicketCategory;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

/**
 * 票档仓储。扣减/回补使用带 remain_stock 条件的 CAS SQL，影响行数是并发安全的判据。
 */
public interface TicketCategoryRepository {

    Optional<TicketCategory> findById(Long id);

    Optional<TicketCategory> findByIdForUpdate(Long id);

    List<TicketCategory> findByProgramId(Long programId, Long showTimeId);

    /**
     * 全量分页读取，供对账任务分批扫描，避免一次性把票档表读进内存。
     */
    List<TicketCategory> findAll(int offset, int limit);

    /**
     * 扣减数据库余量：remain_stock = remain_stock - quantity，且要求 remain_stock >= quantity。
     *
     * @return 影响行数，0 表示余量不足或票档不存在
     */
    int deductStock(Long id, int quantity);

    int deductAvailableStock(Long id, Long programId, Long showTimeId, int quantity, LocalDateTime now);

    /**
     * 回补数据库余量。
     *
     * @return 影响行数，0 表示票档不存在
     */
    int increaseStock(Long id, int quantity);

    void insertBatch(List<TicketCategory> categories);
}
