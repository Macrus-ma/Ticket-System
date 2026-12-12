package com.ticket.program.domain.repository;

import com.ticket.program.domain.model.Seat;

import java.util.List;

/**
 * 座位仓储（数据库对账基准）。Redis 三 Hash 是选座权威，DB 用于持久化与对账恢复。
 */
public interface SeatRepository {

    List<Seat> findByProgramAndCategory(Long programId, Long categoryId);

    long countByProgramAndCategory(Long programId, Long categoryId);

    void batchInsert(List<Seat> seats);

    /** 未售 → 锁定：CAS 保证不会重复锁定，返回实际锁定行数 */
    int lockSeats(Long categoryId, List<String> seatNos, String orderNumber);

    /** 锁定 → 已售：只更新该订单名下的座位 */
    int confirmSeats(String orderNumber);

    /** 锁定/已售 → 未售：只释放该订单名下的座位 */
    int releaseSeats(String orderNumber);
}
